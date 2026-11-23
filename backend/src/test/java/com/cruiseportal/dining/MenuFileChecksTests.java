package com.cruiseportal.dining;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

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
        for (String file : new String[] {"menu-two-pages.pdf", "menu.png", "menu.jpg", "menu-malware.pdf"}) {
            assertThat(MenuFileChecks.check(Files.readAllBytes(directory.resolve(file)), clean).failure()).as(file).isNull();
        }
        assertThat(calls).hasValue(4);
        var expected = java.util.Map.of("menu-eleven-pages.pdf", "TOO_MANY_PAGES", "menu-6001px.png", "IMAGE_TOO_LARGE",
                "menu-over-5mb.pdf", "TOO_LARGE", "menu-text.pdf", "UNSUPPORTED_TYPE", "menu-encrypted.pdf", "UNREADABLE",
                "menu-eicar.pdf", "UNSUPPORTED_TYPE");
        expected.forEach((file, reason) -> {
            try {
                assertThat(MenuFileChecks.check(Files.readAllBytes(directory.resolve(file)), clean).failure()).as(file).isEqualTo(reason);
            } catch (java.io.IOException failure) {
                throw new AssertionError(failure);
            }
        });
        assertThat(calls).hasValue(4);
        assertThat(MenuFileChecks.check(new byte[0], clean).failure()).isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check("%PDF-corrupt".getBytes(java.nio.charset.StandardCharsets.US_ASCII), clean).failure()).isEqualTo("UNREADABLE");
        assertThat(MenuFileChecks.check(new byte[] {(byte) 255, (byte) 216, 0}, clean).failure()).isEqualTo("UNREADABLE");
        byte[] good = Files.readAllBytes(directory.resolve("menu.png"));
        assertThat(MenuFileChecks.check(good, bytes -> "MALWARE_FOUND").failure()).isEqualTo("MALWARE_FOUND");
        assertThat(MenuFileChecks.check(good, bytes -> "SCAN_UNAVAILABLE").failure()).isEqualTo("SCAN_UNAVAILABLE");
        assertThat(MenuFileChecks.check(Files.readAllBytes(directory.resolve("menu-two-pages.pdf")), clean).pages()).isEqualTo(2);
        // 6000 px on the long side passes, so a 24 MP phone photo (5712 px) fits (developer decision, 15 November 2026).
        var widest = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(6000, 1, java.awt.image.BufferedImage.TYPE_INT_RGB), "PNG", widest);
        assertThat(MenuFileChecks.check(widest.toByteArray(), clean).failure()).isNull();
    }

    @Test
    void clamdUsesInstreamAndFailsClosed() throws Exception {
        try (var server = new java.net.ServerSocket(0); var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (String reply : new String[] {"stream: OK\0", "stream: Test-Signature FOUND\0", "stream: ERROR\0"}) {
                var received = executor.submit(() -> {
                    try (var socket = server.accept()) {
                        var in = new java.io.DataInputStream(socket.getInputStream());
                        assertThat(new String(in.readNBytes(10), java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("zINSTREAM\0");
                        var bytes = new ByteArrayOutputStream();
                        for (int count; (count = in.readInt()) != 0;) {
                            bytes.write(in.readNBytes(count));
                        }
                        socket.getOutputStream().write(reply.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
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

    @Test
    void contentLimitsCountCodePointsAndRejectDuplicateIdsAndChanges() {
        var mapper = JsonMapper.builder().build();
        var request = mapper.createObjectNode().put("name", " 🍽 ");
        assertThat(MenuContent.text(request, "name", 1, 1)).isEqualTo("🍽");
        request.put("name", "bad\nname");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> MenuContent.menuName(request)).isInstanceOf(DiningProblem.class);
        var ids = new java.util.HashSet<String>();
        String id = MenuContent.id(mapper.createObjectNode(), ids);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> MenuContent.id(mapper.createObjectNode().put("id", id), ids)).isInstanceOf(DiningProblem.class);
        assertThat(MenuFiles.originalName("C:\\private\\bad\nname.pdf")).isEqualTo("badname.pdf");
    }
}
