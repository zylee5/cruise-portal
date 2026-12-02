package com.cruiseportal.dining.menu.file;

import static org.assertj.core.api.Assertions.assertThat;

import com.cruiseportal.dining.MenuSampleWriter;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.cos.COSString;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MenuFileChecksTests {
    @TempDir Path directory;

    @Test
    void everyGeneratedSampleFollowsTheOrderedChecks() throws Exception {
        MenuSampleWriter.main(new String[] {directory.toString()});
        var calls = new AtomicInteger();
        MenuScanner clean = bytes -> {
            calls.incrementAndGet();
            return null;
        };
        for (String file : new String[] {"menu-two-pages.pdf", "menu.png", "menu.jpg"}) {
            assertThat(MenuFileChecks.check(Files.readAllBytes(directory.resolve(file)), clean).failure()).as(file).isNull();
        }
        assertThat(calls).hasValue(3);
        // menu-malware.pdf carries EICAR inside /EmbeddedFiles; without ClamAV, Layer 1 active-PDF rules reject it.
        var parsedFailures = Map.of(
                "menu-eleven-pages.pdf", "TOO_MANY_PAGES",
                "menu-6001px.png", "IMAGE_TOO_LARGE",
                "menu-encrypted.pdf", "UNREADABLE",
                "menu-malware.pdf", "UNREADABLE");
        parsedFailures.forEach((file, reason) -> {
            try {
                assertThat(MenuFileChecks.check(Files.readAllBytes(directory.resolve(file)), clean).failure()).as(file).isEqualTo(reason);
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        });
        // Scan runs after size + magic bytes, before parsing, so all 4 valid-magic files reached the scanner.
        assertThat(calls).hasValue(7);
        var preScanFailures = Map.of(
                "menu-over-5mb.pdf", "TOO_LARGE",
                "menu-text.pdf", "UNSUPPORTED_TYPE",
                "menu-eicar.pdf", "UNSUPPORTED_TYPE");
        preScanFailures.forEach((file, reason) -> {
            try {
                assertThat(MenuFileChecks.check(Files.readAllBytes(directory.resolve(file)), clean).failure()).as(file).isEqualTo(reason);
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        });
        assertThat(calls).hasValue(7);
        assertThat(MenuFileChecks.check(new byte[0], clean).failure()).isEqualTo("UNREADABLE");
        assertThat(calls).hasValue(7);
        assertThat(MenuFileChecks.check("%PDF-corrupt".getBytes(StandardCharsets.US_ASCII), clean).failure()).isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(new byte[] {(byte) 255, (byte) 216, 0}, clean).failure()).isEqualTo("UNREADABLE");
        assertThat(calls).hasValue(9);
        byte[] good = Files.readAllBytes(directory.resolve("menu.png"));
        assertThat(MenuFileChecks.check(good, bytes -> "MALWARE_FOUND").failure()).isEqualTo("MALWARE_FOUND");
        assertThat(MenuFileChecks.check(good, bytes -> "SCAN_UNAVAILABLE").failure()).isEqualTo("SCAN_UNAVAILABLE");
        assertThat(MenuFileChecks.check(Files.readAllBytes(directory.resolve("menu-two-pages.pdf")), clean).pages()).isEqualTo(2);
        // 6000 px on the long side passes, so a 24 MP phone photo (5712 px) fits (developer decision, 15 November 2026).
        var widest = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(6000, 1, BufferedImage.TYPE_INT_RGB), "PNG", widest);
        assertThat(MenuFileChecks.check(widest.toByteArray(), clean).failure()).isNull();
    }

    @Test
    void malwareScanRunsBeforePdfAndImageParsing() {
        byte[] corruptPdf = "%PDF-1.7\nnot-valid-pdf-body".getBytes(StandardCharsets.US_ASCII);
        byte[] corruptPng = new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 1};
        assertThat(MenuFileChecks.check(corruptPdf, bytes -> "MALWARE_FOUND").failure()).isEqualTo("MALWARE_FOUND");
        assertThat(MenuFileChecks.check(corruptPdf, bytes -> "SCAN_UNAVAILABLE").failure()).isEqualTo("SCAN_UNAVAILABLE");
        assertThat(MenuFileChecks.check(corruptPng, bytes -> "MALWARE_FOUND").failure()).isEqualTo("MALWARE_FOUND");
        assertThat(MenuFileChecks.check(corruptPng, bytes -> "SCAN_UNAVAILABLE").failure()).isEqualTo("SCAN_UNAVAILABLE");
    }

    @Test
    void pdfChainedCompressionFiltersAndDecompressionBombsAreRejected() throws Exception {
        MenuScanner clean = bytes -> null;
        // Chained /FlateDecode filters on one stream.
        byte[] chained = rawPdfWithStream(
                "<< /Filter [/FlateDecode /FlateDecode] /Length %d >>",
                deflate(deflate("BT /F1 12 Tf ET".getBytes(StandardCharsets.US_ASCII))));
        assertThat(MenuFileChecks.check(chained, clean).failure()).isEqualTo("UNREADABLE");

        // Single FlateDecode stream whose decompressed payload exceeds 32 MB.
        var bombStream = new ByteArrayOutputStream();
        try (var deflater = new DeflaterOutputStream(bombStream, new Deflater(Deflater.BEST_COMPRESSION))) {
            byte[] zeros = new byte[64 * 1024];
            for (int i = 0; i < 528; i++) { // 33 MB of zeros compresses to ~33 KB
                deflater.write(zeros);
            }
        }
        byte[] bomb = rawPdfWithStream("<< /Filter /FlateDecode /Length %d >>", bombStream.toByteArray());
        assertThat(bomb.length).isLessThan(MenuFileChecks.LIMIT);
        assertThat(MenuFileChecks.check(bomb, clean).failure()).isEqualTo("UNREADABLE");
    }

    @Test
    void pdfActiveContentAndUnsafeUriSchemesAreRejectedWhileSafeLinksPass() throws Exception {
        MenuScanner clean = bytes -> null;
        assertThat(MenuFileChecks.check(pdfWithCatalogEntry(COSName.getPDFName("JavaScript"), new COSString("app.alert(1)")), clean).failure())
                .isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(pdfWithCatalogEntry(COSName.OPEN_ACTION, actionDict("JavaScript")), clean).failure())
                .isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(pdfWithCatalogEntry(COSName.AA, actionDict("Launch")), clean).failure())
                .isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(pdfWithCatalogEntry(COSName.getPDFName("XFA"), new COSString("form")), clean).failure())
                .isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(pdfWithAction(actionDict("Launch")), clean).failure()).isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(pdfWithAction(uriAction("javascript:alert(1)")), clean).failure()).isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(pdfWithAction(uriAction("file:///etc/passwd")), clean).failure()).isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(pdfWithAction(uriAction("https://moonvoyager.dev/menu")), clean).failure()).isNull();

        // Valid 10-page menu PDF continues to pass.
        assertThat(MenuFileChecks.check(tenPagePdf(), clean).failure()).isNull();
    }

    @Test
    void pngOversizedAncillaryChunksAndSixteenBitRasterBombsAreRejected() throws Exception {
        MenuScanner clean = bytes -> null;
        var basePng = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "PNG", basePng);
        byte[] validPng = basePng.toByteArray();

        // > 1 MB decompressed payload inside a tiny compressed zTXt chunk.
        byte[] bigPayload = deflateZeros(1024 * 1024 + 4096);
        var ztxtData = new ByteArrayOutputStream();
        ztxtData.write("Comment".getBytes(StandardCharsets.US_ASCII));
        ztxtData.write(0);
        ztxtData.write(0);
        ztxtData.write(bigPayload);
        assertThat(MenuFileChecks.check(injectPngChunk(validPng, "zTXt", ztxtData.toByteArray()), clean).failure())
                .isEqualTo("UNREADABLE");

        // > 1 MB decompressed payload inside an iCCP chunk.
        var iccpData = new ByteArrayOutputStream();
        iccpData.write("sRGB".getBytes(StandardCharsets.US_ASCII));
        iccpData.write(0);
        iccpData.write(0);
        iccpData.write(bigPayload);
        assertThat(MenuFileChecks.check(injectPngChunk(validPng, "iCCP", iccpData.toByteArray()), clean).failure())
                .isEqualTo("UNREADABLE");

        // 16-bit RGBA PNG at 3000 x 3000 (sides <= 6000 px, but 3000 * 3000 * 8 = 72 MB > 64 MB budget).
        byte[] rgba16 = minimalPngHeaderOnly(3000, 3000, 16, 6);
        assertThat(MenuFileChecks.check(rgba16, clean).failure()).isEqualTo("IMAGE_TOO_LARGE");
    }

    @Test
    void clamdUsesInstreamAndFailsClosed() throws Exception {
        try (var server = new java.net.ServerSocket(0); var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (String reply : new String[] {"stream: OK\0", "stream: Test-Signature FOUND\0", "stream: ERROR\0"}) {
                var received = executor.submit(() -> {
                    try (var socket = server.accept()) {
                        var in = new java.io.DataInputStream(socket.getInputStream());
                        assertThat(new String(in.readNBytes(10), StandardCharsets.US_ASCII)).isEqualTo("zINSTREAM\0");
                        var bytes = new ByteArrayOutputStream();
                        for (int count; (count = in.readInt()) != 0;) {
                            bytes.write(in.readNBytes(count));
                        }
                        socket.getOutputStream().write(reply.getBytes(StandardCharsets.US_ASCII));
                        return bytes.toByteArray();
                    }
                });
                var result = new ClamdMenuScanner("127.0.0.1", server.getLocalPort()).scan(new byte[] {1, 2, 3});
                assertThat(result).isEqualTo(reply.contains(" OK") ? null : reply.contains("FOUND") ? "MALWARE_FOUND" : "SCAN_UNAVAILABLE");
                assertThat(received.get()).containsExactly(1, 2, 3);
            }
        }
        try (var unused = new java.net.ServerSocket(0)) {
            int port = unused.getLocalPort();
            unused.close();
            assertThat(new ClamdMenuScanner("127.0.0.1", port).scan(new byte[] {1})).isEqualTo("SCAN_UNAVAILABLE");
        }
    }

    private static byte[] pdfWithCatalogEntry(COSName key, org.apache.pdfbox.cos.COSBase value) throws IOException {
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.getDocumentCatalog().getCOSObject().setItem(key, value);
            var out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdfWithAction(COSDictionary action) throws IOException {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            var annot = new COSDictionary();
            annot.setItem(COSName.TYPE, COSName.ANNOT);
            annot.setItem(COSName.SUBTYPE, COSName.getPDFName("Link"));
            annot.setItem(COSName.A, action);
            var annots = new COSArray();
            annots.add(annot);
            page.getCOSObject().setItem(COSName.ANNOTS, annots);
            var out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static COSDictionary actionDict(String subtype) {
        var dict = new COSDictionary();
        dict.setItem(COSName.TYPE, COSName.getPDFName("Action"));
        dict.setItem(COSName.S, COSName.getPDFName(subtype));
        return dict;
    }

    private static COSDictionary uriAction(String uri) {
        var dict = actionDict("URI");
        dict.setItem(COSName.URI, new COSString(uri));
        return dict;
    }

    private static byte[] tenPagePdf() throws IOException {
        try (var doc = new PDDocument()) {
            for (int i = 0; i < 10; i++) {
                var page = new PDPage();
                doc.addPage(page);
                try (var stream = new PDPageContentStream(doc, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    stream.newLineAtOffset(40, 720);
                    stream.showText("Menu page " + (i + 1));
                    stream.endText();
                }
            }
            var out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] rawPdfWithStream(String dictTemplate, byte[] streamBytes) throws IOException {
        try (var doc = new PDDocument()) {
            var page = new PDPage();
            doc.addPage(page);
            var extra = new COSStream();
            if (dictTemplate.contains("[/FlateDecode /FlateDecode]")) {
                var filters = new COSArray();
                filters.add(COSName.FLATE_DECODE);
                filters.add(COSName.FLATE_DECODE);
                extra.setItem(COSName.FILTER, filters);
            } else {
                extra.setItem(COSName.FILTER, COSName.FLATE_DECODE);
            }
            try (var raw = extra.createRawOutputStream()) {
                raw.write(streamBytes);
            }
            page.getCOSObject().setItem(COSName.getPDFName("TestStream"), extra);
            var out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] deflate(byte[] input) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var deflater = new DeflaterOutputStream(out)) {
            deflater.write(input);
        }
        return out.toByteArray();
    }

    private static byte[] deflateZeros(int count) throws IOException {
        var out = new ByteArrayOutputStream();
        try (var deflater = new DeflaterOutputStream(out, new Deflater(Deflater.BEST_COMPRESSION))) {
            byte[] chunk = new byte[16 * 1024];
            int remaining = count;
            while (remaining > 0) {
                int n = Math.min(chunk.length, remaining);
                deflater.write(chunk, 0, n);
                remaining -= n;
            }
        }
        return out.toByteArray();
    }

    private static byte[] injectPngChunk(byte[] validPng, String chunkType, byte[] data) throws IOException {
        // Insert before the 12-byte IEND chunk at the end.
        int iendOffset = validPng.length - 12;
        var out = new ByteArrayOutputStream();
        out.write(validPng, 0, iendOffset);
        writePngChunk(out, chunkType, data);
        out.write(validPng, iendOffset, 12);
        return out.toByteArray();
    }

    private static byte[] minimalPngHeaderOnly(int width, int height, int bitDepth, int colorType) throws IOException {
        var out = new ByteArrayOutputStream();
        out.write(new byte[] {(byte) 137, 80, 78, 71, 13, 10, 26, 10});
        var ihdr = new ByteArrayOutputStream();
        var dos = new DataOutputStream(ihdr);
        dos.writeInt(width);
        dos.writeInt(height);
        dos.writeByte(bitDepth);
        dos.writeByte(colorType);
        dos.writeByte(0);
        dos.writeByte(0);
        dos.writeByte(0);
        writePngChunk(out, "IHDR", ihdr.toByteArray());
        writePngChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void writePngChunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
        var dos = new DataOutputStream(out);
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        dos.writeInt(data.length);
        dos.write(typeBytes);
        dos.write(data);
        var crc = new CRC32();
        crc.update(typeBytes);
        crc.update(data);
        dos.writeInt((int) crc.getValue());
    }
}
