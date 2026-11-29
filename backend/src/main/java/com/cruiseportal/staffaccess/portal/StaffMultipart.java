package com.cruiseportal.staffaccess.portal;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Bounded multipart parser for the two fields accepted by menu uploads. Public within the staffaccess module only. */
public final class StaffMultipart {
    public static final int FILE_LIMIT = 5 * 1024 * 1024;
    public static final int BODY_LIMIT = FILE_LIMIT + 16384;

    public static final class FileTooLarge extends IllegalArgumentException {}

    public static Map<String, String> parse(String contentType, byte[] body) {
        if (contentType == null) {
            throw new IllegalArgumentException("multipart");
        }
        var boundary = Pattern.compile("(?:^|;)\\s*boundary=(?:\"([^\"]+)\"|([^;\\s]+))", Pattern.CASE_INSENSITIVE).matcher(contentType);
        if (!contentType.toLowerCase(java.util.Locale.ROOT).startsWith("multipart/form-data;") || !boundary.find()) {
            throw new IllegalArgumentException("multipart");
        }
        String value = boundary.group(1) == null ? boundary.group(2) : boundary.group(1);
        if (value.length() > 70 || !value.matches("[a-zA-Z0-9'()+_,./:=? -]+")) {
            throw new IllegalArgumentException("multipart");
        }
        String wire = new String(body, StandardCharsets.ISO_8859_1);
        String delimiter = "--" + value;
        if (!wire.startsWith(delimiter + "\r\n") || !wire.endsWith(delimiter + "--\r\n") && !wire.endsWith(delimiter + "--")) {
            throw new IllegalArgumentException("multipart");
        }
        var result = new HashMap<String, String>();
        int offset = delimiter.length() + 2;
        while (offset < wire.length()) {
            int headerEnd = wire.indexOf("\r\n\r\n", offset);
            if (headerEnd < 0 || headerEnd - offset > 8192) {
                throw new IllegalArgumentException("multipart");
            }
            String headers = wire.substring(offset, headerEnd);
            var disposition = Pattern.compile("(?im)^Content-Disposition: form-data;\\s*name=\"(file|mutationId)\"(?:;\\s*filename=\"([^\"\\r\\n]*)\")?\\s*$").matcher(headers);
            if (!disposition.find()) {
                throw new IllegalArgumentException("multipart");
            }
            String field = disposition.group(1);
            int end = wire.indexOf("\r\n" + delimiter, headerEnd + 4);
            if (end < 0 || result.containsKey(field)) {
                throw new IllegalArgumentException("multipart");
            }
            if (field.equals("file") && end - headerEnd - 4 > FILE_LIMIT) {
                throw new FileTooLarge();
            }
            byte[] content = wire.substring(headerEnd + 4, end).getBytes(StandardCharsets.ISO_8859_1);
            if (field.equals("file")) {
                result.put("file", Base64.getEncoder().encodeToString(content));
                result.put("filename", disposition.group(2) == null ? "file" : new String(disposition.group(2).getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
            } else {
                if (content.length > 36) {
                    throw new IllegalArgumentException("mutationId");
                }
                result.put(field, new String(content, StandardCharsets.US_ASCII));
            }
            offset = end + 2 + delimiter.length();
            if (wire.startsWith("--", offset)) {
                break;
            }
            if (!wire.startsWith("\r\n", offset)) {
                throw new IllegalArgumentException("multipart");
            }
            offset += 2;
        }
        if (!result.containsKey("file") || !result.containsKey("mutationId")) {
            throw new IllegalArgumentException("multipart");
        }
        return result;
    }

    private StaffMultipart() {}
}
