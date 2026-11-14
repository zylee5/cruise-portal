package com.cruiseportal.dining;

import java.io.DataOutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class ClamdMenuScanner implements MenuScanner {
    private final String host;
    private final int port;

    ClamdMenuScanner(@Value("${dining.files.scanner-host:clamav}") String host,
            @Value("${dining.files.scanner-port:3310}") int port) {
        this.host = host;
        this.port = port;
    }

    @Override
    public String scan(byte[] content) {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(90).toNanos();
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), 5000);
            socket.setSoTimeout(5000);
            var out = new DataOutputStream(socket.getOutputStream());
            out.write("zINSTREAM\0".getBytes(StandardCharsets.US_ASCII));
            for (int offset = 0; offset < content.length; offset += 8192) {
                if (System.nanoTime() > deadline) {
                    return "SCAN_UNAVAILABLE";
                }
                int count = Math.min(8192, content.length - offset);
                out.writeInt(count);
                out.write(content, offset, count);
            }
            out.writeInt(0);
            out.flush();
            var response = new java.io.ByteArrayOutputStream();
            for (int c; (c = socket.getInputStream().read()) > 0 && response.size() < 1024;) {
                response.write(c);
                if (System.nanoTime() > deadline) {
                    return "SCAN_UNAVAILABLE";
                }
            }
            String value = response.toString(StandardCharsets.US_ASCII);
            if (value.equals("stream: OK")) {
                return null;
            }
            return value.startsWith("stream: ") && value.endsWith(" FOUND") ? "MALWARE_FOUND" : "SCAN_UNAVAILABLE";
        } catch (java.io.IOException unavailable) {
            return "SCAN_UNAVAILABLE";
        }
    }
}
