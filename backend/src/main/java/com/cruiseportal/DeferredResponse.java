package com.cruiseportal;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Buffers status, headers, and body in memory until the portal adapter commits the request transaction (TDD §4.3).
 * Prevents container error dispatch or premature byte output before commit.
 */
public final class DeferredResponse extends HttpServletResponseWrapper {
    private static final Set<String> ADAPTER_OWNED_HEADERS = Set.of(
            "x-request-id", "set-cookie", "content-length", "transfer-encoding");

    public static final class SendErrorException extends RuntimeException {
        private final int status;

        public SendErrorException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private int status = SC_OK;
    private String contentType;
    private String characterEncoding = StandardCharsets.UTF_8.name();
    private final Map<String, String> headerNames = new LinkedHashMap<>();
    private final Map<String, List<String>> headers = new LinkedHashMap<>();
    private final ByteArrayOutputStream body = new ByteArrayOutputStream();
    private PrintWriter writer;
    private ServletOutputStream outputStream;

    public DeferredResponse(HttpServletResponse response) {
        super(response);
    }

    @Override
    public void setStatus(int sc) {
        status = sc;
    }

    @Override
    public int getStatus() {
        return status;
    }

    @Override
    public void setContentType(String type) {
        contentType = type;
        if (type == null) {
            removeHeader("Content-Type");
            return;
        }
        setHeaderInternal("Content-Type", type);
    }

    @Override
    public String getContentType() {
        return contentType;
    }

    @Override
    public void setCharacterEncoding(String encoding) {
        if (encoding != null && writer == null) {
            characterEncoding = encoding;
        }
    }

    @Override
    public String getCharacterEncoding() {
        return characterEncoding;
    }

    @Override
    public void setContentLength(int len) {
        // Length is determined when writeTo emits the buffered bytes after commit.
    }

    @Override
    public void setContentLengthLong(long len) {
        // Length is determined when writeTo emits the buffered bytes after commit.
    }

    @Override
    public void setHeader(String name, String value) {
        if (name == null) {
            return;
        }
        if ("content-type".equalsIgnoreCase(name)) {
            setContentType(value);
            return;
        }
        setHeaderInternal(name, value);
    }

    @Override
    public void addHeader(String name, String value) {
        if (name == null || value == null) {
            return;
        }
        if ("content-type".equalsIgnoreCase(name)) {
            setContentType(value);
            return;
        }
        String key = name.toLowerCase(Locale.ROOT);
        headerNames.putIfAbsent(key, name);
        headers.computeIfAbsent(key, ignored -> new ArrayList<>()).add(value);
    }

    @Override
    public void setIntHeader(String name, int value) {
        setHeader(name, Integer.toString(value));
    }

    @Override
    public void addIntHeader(String name, int value) {
        addHeader(name, Integer.toString(value));
    }

    @Override
    public void setDateHeader(String name, long date) {
        setHeader(name, formatDate(date));
    }

    @Override
    public void addDateHeader(String name, long date) {
        addHeader(name, formatDate(date));
    }

    @Override
    public boolean containsHeader(String name) {
        return name != null && headers.containsKey(name.toLowerCase(Locale.ROOT));
    }

    @Override
    public String getHeader(String name) {
        if (name == null) {
            return null;
        }
        List<String> values = headers.get(name.toLowerCase(Locale.ROOT));
        return values == null || values.isEmpty() ? null : values.getFirst();
    }

    @Override
    public Collection<String> getHeaders(String name) {
        if (name == null) {
            return List.of();
        }
        List<String> values = headers.get(name.toLowerCase(Locale.ROOT));
        return values == null ? List.of() : List.copyOf(values);
    }

    @Override
    public Collection<String> getHeaderNames() {
        return List.copyOf(headerNames.values());
    }

    @Override
    public ServletOutputStream getOutputStream() {
        if (writer != null) {
            throw new IllegalStateException("getWriter() has already been called for this response");
        }
        if (outputStream == null) {
            outputStream = new ServletOutputStream() {
                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener writeListener) {
                    // Buffered synchronous output.
                }

                @Override
                public void write(int b) {
                    body.write(b);
                }

                @Override
                public void write(byte[] b, int off, int len) {
                    body.write(b, off, len);
                }
            };
        }
        return outputStream;
    }

    @Override
    public PrintWriter getWriter() {
        if (outputStream != null) {
            throw new IllegalStateException("getOutputStream() has already been called for this response");
        }
        if (writer == null) {
            writer = new PrintWriter(new OutputStreamWriter(body, Charset.forName(characterEncoding)), false);
        }
        return writer;
    }

    @Override
    public void flushBuffer() {
        if (writer != null) {
            writer.flush();
        }
    }

    @Override
    public boolean isCommitted() {
        return false;
    }

    @Override
    public void resetBuffer() {
        body.reset();
        writer = null;
        outputStream = null;
    }

    @Override
    public void reset() {
        status = SC_OK;
        contentType = null;
        headerNames.clear();
        headers.clear();
        resetBuffer();
    }

    @Override
    public void sendError(int sc) {
        throw new SendErrorException(sc, null);
    }

    @Override
    public void sendError(int sc, String msg) {
        throw new SendErrorException(sc, msg);
    }

    @Override
    public void sendRedirect(String location) {
        throw new SendErrorException(SC_INTERNAL_SERVER_ERROR, "Redirect is not permitted before commit");
    }

    @Override
    public void sendRedirect(String location, int sc, boolean clearBuffer) {
        throw new SendErrorException(SC_INTERNAL_SERVER_ERROR, "Redirect is not permitted before commit");
    }

    @Override
    public void addCookie(Cookie cookie) {
        throw new UnsupportedOperationException("Cookies are written by the portal adapter after commit");
    }

    /** Writes the buffered status, headers, and body to the real response after transaction commit. */
    public void writeTo(HttpServletResponse target) throws IOException {
        if (writer != null) {
            writer.flush();
        }
        target.setStatus(status);
        for (var entry : headers.entrySet()) {
            String key = entry.getKey();
            if (ADAPTER_OWNED_HEADERS.contains(key) || "content-type".equals(key)) {
                continue;
            }
            if ("cache-control".equals(key)) {
                var values = entry.getValue();
                if (values.size() != 1 || !values.getFirst().toLowerCase(Locale.ROOT).contains("no-store")) {
                    continue;
                }
            }
            String name = headerNames.get(key);
            boolean first = true;
            for (String value : entry.getValue()) {
                if (first) {
                    target.setHeader(name, value);
                    first = false;
                } else {
                    target.addHeader(name, value);
                }
            }
        }
        if (contentType != null) {
            target.setContentType(contentType);
        }
        byte[] bytes = body.toByteArray();
        if (bytes.length > 0) {
            target.getOutputStream().write(bytes);
        }
    }

    private void setHeaderInternal(String name, String value) {
        String key = name.toLowerCase(Locale.ROOT);
        if (value == null) {
            removeHeader(name);
            return;
        }
        headerNames.put(key, name);
        var values = new ArrayList<String>(1);
        values.add(value);
        headers.put(key, values);
    }

    private void removeHeader(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        headerNames.remove(key);
        headers.remove(key);
    }

    private static String formatDate(long epochMillis) {
        return DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(epochMillis).atOffset(ZoneOffset.UTC));
    }
}
