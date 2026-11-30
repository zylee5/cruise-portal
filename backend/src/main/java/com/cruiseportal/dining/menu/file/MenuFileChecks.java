package com.cruiseportal.dining.menu.file;

import java.io.ByteArrayInputStream;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;

public final class MenuFileChecks {
    public static final int LIMIT = 5 * 1024 * 1024;
    /** The long side of an image. Checked before the pixels are decoded, so one decode uses at most about 144 MB. */
    static final int MAX_IMAGE_SIDE = 6000;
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
        Integer pages = null;
        try {
            if (type.equals("PDF")) {
                try (var doc = Loader.loadPDF(bytes)) {
                    pages = doc.getNumberOfPages();
                    if (doc.isEncrypted() || pages < 1) {
                        return new Result(type, pages, "UNREADABLE");
                    }
                    if (pages > 10) {
                        return new Result(type, pages, "TOO_MANY_PAGES");
                    }
                    // Force page resources and content streams to parse, including compressed streams.
                    var parser = new org.apache.pdfbox.contentstream.PDFStreamEngine() {};
                    for (var page : doc.getPages()) {
                        parser.processPage(page);
                    }
                }
            } else {
                try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                    var readers = ImageIO.getImageReaders(input);
                    if (!readers.hasNext()) {
                        return new Result(type, null, "UNREADABLE");
                    }
                    var reader = readers.next();
                    try {
                        reader.setInput(input);
                        // Check dimensions before allocating decoded pixels.
                        if (Math.max(reader.getWidth(0), reader.getHeight(0)) > MAX_IMAGE_SIDE) {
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
        } catch (java.io.IOException | RuntimeException invalid) {
            return new Result(type, pages, "UNREADABLE");
        }
        return new Result(type, pages, scanner.scan(bytes));
    }

    private static boolean starts(byte[] bytes, byte[] prefix) {
        return bytes.length >= prefix.length && Arrays.equals(bytes, 0, prefix.length, prefix, 0, prefix.length);
    }

    private MenuFileChecks() {}
}
