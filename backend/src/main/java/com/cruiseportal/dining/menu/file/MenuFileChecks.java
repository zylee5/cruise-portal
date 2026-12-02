package com.cruiseportal.dining.menu.file;

import java.awt.image.DataBuffer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFStreamEngine;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;

public final class MenuFileChecks {
    public static final int LIMIT = 5 * 1024 * 1024;
    /** The long side of an image. Checked before pixels are decoded alongside {@link #MAX_IMAGE_RASTER_BYTES}. */
    static final int MAX_IMAGE_SIDE = 6000;
    static final long MAX_IMAGE_RASTER_BYTES = 64L * 1024 * 1024;
    static final int MAX_PNG_ANCILLARY_BYTES = 1024 * 1024;
    static final long MAX_PDF_MEMORY_BYTES = 32L * 1024 * 1024;
    static final long MAX_PDF_DECOMPRESSED_BYTES = 32L * 1024 * 1024;
    static final int MAX_PDF_COS_OBJECTS = 10_000;
    static final int MAX_PDF_PAGES = 10;

    private static final int DEFAULT_BYTES_PER_PIXEL = 8;
    private static final int MAX_PDF_FILTERS = 2;
    private static final int MAX_INDIRECT_DEPTH = 16;

    private static final Set<String> COMPRESSION_FILTERS = Set.of(
            "FlateDecode", "Fl",
            "LZWDecode", "LZW",
            "RunLengthDecode", "RL",
            "CCITTFaxDecode", "CCF",
            "JBIG2Decode",
            "DCTDecode", "DCT",
            "JPXDecode");

    private static final Set<String> FORBIDDEN_PDF_KEYS = Set.of(
            "JavaScript", "JS", "OpenAction", "AA", "Launch",
            "GoToR", "GoToE", "SubmitForm", "ImportData",
            "RichMedia", "EmbeddedFiles", "XFA");

    private static final Set<String> FORBIDDEN_ACTION_SUBTYPES = Set.of(
            "JavaScript", "JS", "Launch", "GoToR", "GoToE",
            "SubmitForm", "ImportData", "RichMedia");

    public record Result(String type, Integer pages, String failure) {}

    public static Result check(byte[] bytes, MenuScanner scanner) {
        if (bytes.length > LIMIT) {
            return new Result(null, null, "TOO_LARGE");
        }
        if (bytes.length == 0) {
            return new Result(null, null, "UNREADABLE");
        }
        String type = starts(bytes, new byte[] {37, 80, 68, 70, 45}) ? "PDF"
                : starts(bytes, new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10}) ? "PNG"
                : starts(bytes, new byte[] {(byte) 255, (byte) 216}) ? "JPEG" : null;
        if (type == null) {
            return new Result(null, null, "UNSUPPORTED_TYPE");
        }
        String scanFailure = scanner.scan(bytes);
        if (scanFailure != null) {
            return new Result(type, null, scanFailure);
        }
        Integer pages = null;
        try {
            if (type.equals("PDF")) {
                var cache = MemoryUsageSetting.setupMainMemoryOnly(MAX_PDF_MEMORY_BYTES).streamCache;
                try (var doc = Loader.loadPDF(new RandomAccessReadBuffer(bytes), "", null, null, cache)) {
                    pages = doc.getNumberOfPages();
                    if (doc.isEncrypted() || pages < 1) {
                        return new Result(type, pages, "UNREADABLE");
                    }
                    if (pages > MAX_PDF_PAGES) {
                        return new Result(type, pages, "TOO_MANY_PAGES");
                    }
                    inspectPdf(doc);
                    // Force page resources and content streams to parse after COS graph bounds pass.
                    var parser = new PDFStreamEngine() {};
                    for (var page : doc.getPages()) {
                        parser.processPage(page);
                    }
                }
            } else {
                if (type.equals("PNG")) {
                    String pngFailure = preScanPng(bytes);
                    if (pngFailure != null) {
                        return new Result(type, null, pngFailure);
                    }
                }
                String formatName = type.equals("PNG") ? "png" : "jpeg";
                try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                    var readers = ImageIO.getImageReadersByFormatName(formatName);
                    if (!readers.hasNext()) {
                        return new Result(type, null, "UNREADABLE");
                    }
                    var reader = readers.next();
                    try {
                        reader.setInput(input, true, true);
                        int width = reader.getWidth(0);
                        int height = reader.getHeight(0);
                        if (width <= 0 || height <= 0) {
                            return new Result(type, null, "UNREADABLE");
                        }
                        if (Math.max(width, height) > MAX_IMAGE_SIDE) {
                            return new Result(type, null, "IMAGE_TOO_LARGE");
                        }
                        long bytesPerPixel = estimateBytesPerPixel(reader);
                        if (exceedsRasterBudget(width, height, bytesPerPixel)) {
                            return new Result(type, null, "IMAGE_TOO_LARGE");
                        }
                        if (reader.read(0) == null) {
                            return new Result(type, null, "UNREADABLE");
                        }
                    } finally {
                        reader.dispose();
                    }
                }
            }
        } catch (IOException | RuntimeException invalid) {
            return new Result(type, pages, "UNREADABLE");
        }
        return new Result(type, pages, null);
    }

    private static void inspectPdf(PDDocument doc) throws IOException {
        var visited = new IdentityHashMap<COSBase, Boolean>();
        var stack = new ArrayDeque<COSBase>();
        COSDictionary trailer = doc.getDocument().getTrailer();
        if (trailer != null) {
            stack.push(trailer);
        }
        if (doc.getDocumentCatalog() != null && doc.getDocumentCatalog().getCOSObject() != null) {
            stack.push(doc.getDocumentCatalog().getCOSObject());
        }
        for (var key : doc.getDocument().getXrefTable().keySet()) {
            COSObject object = doc.getDocument().getObjectFromPool(key);
            if (object != null) {
                stack.push(object);
            }
        }
        int objectCount = 0;
        long decompressedBytes = 0;
        byte[] buffer = new byte[8192];
        while (!stack.isEmpty()) {
            COSBase current = stack.pop();
            if (visited.put(current, Boolean.TRUE) != null) {
                continue;
            }
            if (++objectCount > MAX_PDF_COS_OBJECTS) {
                throw new IOException("PDF COS object limit exceeded");
            }
            if (current instanceof COSObject indirect) {
                COSBase target = indirect.getObject();
                if (target != null && !visited.containsKey(target)) {
                    stack.push(target);
                }
            } else if (current instanceof COSArray array) {
                for (int i = 0; i < array.size(); i++) {
                    COSBase item = array.get(i);
                    if (item != null && !visited.containsKey(item)) {
                        stack.push(item);
                    }
                }
            } else if (current instanceof COSDictionary dict) {
                if (dict instanceof COSStream stream) {
                    checkStreamFilters(stream);
                    decompressedBytes = countDecompressedStreamBytes(stream, decompressedBytes, buffer);
                }
                for (var entry : dict.entrySet()) {
                    COSName key = entry.getKey();
                    COSBase rawValue = entry.getValue();
                    COSBase value = resolve(rawValue);
                    if (FORBIDDEN_PDF_KEYS.contains(key.getName())) {
                        throw new IOException("Forbidden PDF feature: " + key.getName());
                    }
                    if (COSName.S.equals(key) && value instanceof COSName subtype) {
                        if (FORBIDDEN_ACTION_SUBTYPES.contains(subtype.getName())) {
                            throw new IOException("Forbidden PDF action subtype: " + subtype.getName());
                        }
                        if ("URI".equals(subtype.getName())) {
                            requireSafeHttpUri(resolve(dict.getItem(COSName.URI)));
                        }
                    }
                    if (COSName.SUBTYPE.equals(key) && value instanceof COSName subtype
                            && "RichMedia".equals(subtype.getName())) {
                        throw new IOException("Forbidden PDF RichMedia subtype");
                    }
                    if (COSName.URI.equals(key)) {
                        requireSafeHttpUri(value);
                    }
                    if (rawValue != null && !visited.containsKey(rawValue)) {
                        stack.push(rawValue);
                    }
                }
            }
        }
    }

    private static COSBase resolve(COSBase base) throws IOException {
        COSBase current = base;
        for (int depth = 0; current instanceof COSObject indirect; depth++) {
            if (depth >= MAX_INDIRECT_DEPTH) {
                throw new IOException("PDF indirect reference cycle");
            }
            current = indirect.getObject();
        }
        return current;
    }

    private static void checkStreamFilters(COSStream stream) throws IOException {
        COSBase filters = resolve(stream.getFilters());
        if (filters == null) {
            return;
        }
        List<String> filterNames = new ArrayList<>();
        if (filters instanceof COSName single) {
            filterNames.add(single.getName());
        } else if (filters instanceof COSArray array) {
            if (array.size() > MAX_PDF_FILTERS) {
                throw new IOException("Too many PDF stream filters");
            }
            for (int i = 0; i < array.size(); i++) {
                COSBase item = resolve(array.get(i));
                if (!(item instanceof COSName name)) {
                    throw new IOException("Invalid PDF stream filter");
                }
                filterNames.add(name.getName());
            }
        } else {
            throw new IOException("Invalid PDF /Filter value");
        }
        int compressionCount = 0;
        for (String name : filterNames) {
            if (COMPRESSION_FILTERS.contains(name)) {
                compressionCount++;
                if (compressionCount > 1) {
                    throw new IOException("Nested or chained PDF compression filters");
                }
            }
        }
    }

    private static long countDecompressedStreamBytes(COSStream stream, long currentTotal, byte[] buffer)
            throws IOException {
        long total = currentTotal;
        try (InputStream decoded = stream.createInputStream()) {
            int read;
            while ((read = decoded.read(buffer)) != -1) {
                total += read;
                if (total > MAX_PDF_DECOMPRESSED_BYTES) {
                    throw new IOException("PDF decompressed stream budget exceeded");
                }
            }
        }
        return total;
    }

    private static void requireSafeHttpUri(COSBase value) throws IOException {
        if (!(value instanceof COSString str)) {
            throw new IOException("Invalid PDF /URI value");
        }
        String raw = str.getString();
        if (raw == null) {
            throw new IOException("Null PDF /URI value");
        }
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch <= 0x1F || ch == 0x7F) {
                throw new IOException("Control character in PDF /URI");
            }
        }
        String trimmed = raw.trim();
        int colon = trimmed.indexOf(':');
        if (colon <= 0) {
            throw new IOException("Missing scheme in PDF /URI");
        }
        String scheme = trimmed.substring(0, colon).toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IOException("Disallowed PDF /URI scheme: " + scheme);
        }
    }

    private static String preScanPng(byte[] bytes) {
        int pos = 8;
        boolean sawIhdr = false;
        boolean sawIend = false;
        int ancillaryDecompressed = 0;
        while (pos < bytes.length) {
            if (pos + 12 > bytes.length) {
                return "UNREADABLE";
            }
            long rawLength = Integer.toUnsignedLong(ByteBuffer.wrap(bytes, pos, 4).getInt());
            if (rawLength > bytes.length - pos - 12L) {
                return "UNREADABLE";
            }
            int length = (int) rawLength;
            int typeStart = pos + 4;
            for (int i = 0; i < 4; i++) {
                byte b = bytes[typeStart + i];
                boolean letter = (b >= 'A' && b <= 'Z') || (b >= 'a' && b <= 'z');
                if (!letter) {
                    return "UNREADABLE";
                }
            }
            String chunkType = new String(bytes, typeStart, 4, StandardCharsets.US_ASCII);
            int dataStart = pos + 8;
            int crcStart = dataStart + length;
            var crc = new CRC32();
            crc.update(bytes, typeStart, 4 + length);
            int expectedCrc = ByteBuffer.wrap(bytes, crcStart, 4).getInt();
            if ((int) crc.getValue() != expectedCrc) {
                return "UNREADABLE";
            }
            if (!sawIhdr) {
                if (!"IHDR".equals(chunkType) || length != 13) {
                    return "UNREADABLE";
                }
                String ihdrFailure = checkPngIhdr(bytes, dataStart);
                if (ihdrFailure != null) {
                    return ihdrFailure;
                }
                sawIhdr = true;
            } else if ("IHDR".equals(chunkType)) {
                return "UNREADABLE";
            } else if ("zTXt".equals(chunkType) || "iCCP".equals(chunkType)) {
                int inflated = inflatePngTextChunk(bytes, dataStart, length, ancillaryDecompressed);
                if (inflated < 0) {
                    return "UNREADABLE";
                }
                ancillaryDecompressed = inflated;
            } else if ("iTXt".equals(chunkType)) {
                int inflated = inflatePngItxtChunk(bytes, dataStart, length, ancillaryDecompressed);
                if (inflated < 0) {
                    return "UNREADABLE";
                }
                ancillaryDecompressed = inflated;
            } else if ("IEND".equals(chunkType)) {
                if (length != 0) {
                    return "UNREADABLE";
                }
                sawIend = true;
                pos = crcStart + 4;
                break;
            }
            pos = crcStart + 4;
        }
        return (sawIhdr && sawIend) ? null : "UNREADABLE";
    }

    private static String checkPngIhdr(byte[] bytes, int offset) {
        int width = ByteBuffer.wrap(bytes, offset, 4).getInt();
        int height = ByteBuffer.wrap(bytes, offset + 4, 4).getInt();
        int bitDepth = bytes[offset + 8] & 0xFF;
        int colorType = bytes[offset + 9] & 0xFF;
        int compression = bytes[offset + 10] & 0xFF;
        int filter = bytes[offset + 11] & 0xFF;
        int interlace = bytes[offset + 12] & 0xFF;
        if (width <= 0 || height <= 0 || compression != 0 || filter != 0 || (interlace != 0 && interlace != 1)) {
            return "UNREADABLE";
        }
        int channels = switch (colorType) {
            case 0 -> (bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8 || bitDepth == 16) ? 1 : -1;
            case 2 -> (bitDepth == 8 || bitDepth == 16) ? 3 : -1;
            case 3 -> (bitDepth == 1 || bitDepth == 2 || bitDepth == 4 || bitDepth == 8) ? 1 : -1;
            case 4 -> (bitDepth == 8 || bitDepth == 16) ? 2 : -1;
            case 6 -> (bitDepth == 8 || bitDepth == 16) ? 4 : -1;
            default -> -1;
        };
        if (channels < 0) {
            return "UNREADABLE";
        }
        if (Math.max(width, height) > MAX_IMAGE_SIDE) {
            return "IMAGE_TOO_LARGE";
        }
        long bytesPerPixel = Math.max(1L, ((long) channels * bitDepth + 7L) / 8L);
        if (exceedsRasterBudget(width, height, bytesPerPixel)) {
            return "IMAGE_TOO_LARGE";
        }
        return null;
    }

    private static int inflatePngTextChunk(byte[] bytes, int dataStart, int length, int currentTotal) {
        int end = dataStart + length;
        int nul = findNull(bytes, dataStart, end);
        if (nul < 0 || nul == dataStart || nul + 2 > end) {
            return -1;
        }
        if (bytes[nul + 1] != 0) {
            return -1;
        }
        return inflateBounded(bytes, nul + 2, end - (nul + 2), currentTotal);
    }

    private static int inflatePngItxtChunk(byte[] bytes, int dataStart, int length, int currentTotal) {
        int end = dataStart + length;
        int kwEnd = findNull(bytes, dataStart, end);
        if (kwEnd < 0 || kwEnd == dataStart || kwEnd + 3 > end) {
            return -1;
        }
        int compressionFlag = bytes[kwEnd + 1] & 0xFF;
        int compressionMethod = bytes[kwEnd + 2] & 0xFF;
        int langEnd = findNull(bytes, kwEnd + 3, end);
        if (langEnd < 0) {
            return -1;
        }
        int transEnd = findNull(bytes, langEnd + 1, end);
        if (transEnd < 0) {
            return -1;
        }
        if (compressionFlag == 0) {
            return currentTotal;
        }
        if (compressionFlag != 1 || compressionMethod != 0) {
            return -1;
        }
        int textStart = transEnd + 1;
        return inflateBounded(bytes, textStart, end - textStart, currentTotal);
    }

    private static int findNull(byte[] bytes, int start, int end) {
        for (int i = start; i < end; i++) {
            if (bytes[i] == 0) {
                return i;
            }
        }
        return -1;
    }

    private static int inflateBounded(byte[] bytes, int offset, int length, int currentTotal) {
        var inflater = new Inflater();
        int total = currentTotal;
        byte[] buffer = new byte[4096];
        try (var in = new InflaterInputStream(new ByteArrayInputStream(bytes, offset, length), inflater)) {
            int read;
            while ((read = in.read(buffer)) != -1) {
                total += read;
                if (total > MAX_PNG_ANCILLARY_BYTES) {
                    return -1;
                }
            }
            return total;
        } catch (IOException | RuntimeException malformed) {
            return -1;
        } finally {
            inflater.end();
        }
    }

    private static long estimateBytesPerPixel(ImageReader reader) throws IOException {
        ImageTypeSpecifier spec = reader.getRawImageType(0);
        if (spec == null) {
            var types = reader.getImageTypes(0);
            if (types != null && types.hasNext()) {
                spec = types.next();
            }
        }
        if (spec == null) {
            return DEFAULT_BYTES_PER_PIXEL;
        }
        long bytes = 0;
        if (spec.getColorModel() != null) {
            int bits = spec.getColorModel().getPixelSize();
            if (bits > 0) {
                bytes = Math.max(bytes, (bits + 7L) / 8L);
            }
        }
        if (spec.getSampleModel() != null) {
            int dataBits = DataBuffer.getDataTypeSize(spec.getSampleModel().getDataType());
            int bands = spec.getNumBands();
            if (dataBits > 0 && bands > 0) {
                bytes = Math.max(bytes, ((long) dataBits * bands + 7L) / 8L);
            }
        }
        return bytes > 0 ? bytes : DEFAULT_BYTES_PER_PIXEL;
    }

    private static boolean exceedsRasterBudget(int width, int height, long bytesPerPixel) {
        long pixels = (long) width * (long) height;
        return pixels > MAX_IMAGE_RASTER_BYTES / bytesPerPixel;
    }

    private static boolean starts(byte[] bytes, byte[] prefix) {
        return bytes.length >= prefix.length && Arrays.equals(bytes, 0, prefix.length, prefix, 0, prefix.length);
    }

    private MenuFileChecks() {}
}
