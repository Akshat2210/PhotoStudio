package com.gurukripa.photostudio;

final class DesignRules {
    private DesignRules() { }
    static String validate(String value) {
        String id = value == null ? "" : value.trim();
        if (id.codePointCount(0, id.length()) > 50 || id.chars().anyMatch(c -> c < 32 || c == 127))
            throw new IllegalArgumentException("Design ID must have at most 50 characters and no control characters.");
        return id;
    }
    static String qrContent(String designId, String prefix) {
        String id = validate(designId);
        if (id.isEmpty()) throw new IllegalArgumentException("Enter a Design ID before adding a QR code.");
        String p = prefix == null ? "" : prefix;
        if (p.length() > 30 || p.chars().anyMatch(c -> c < 32 || c == 127)) throw new IllegalArgumentException("QR prefix is invalid.");
        return p + id;
    }
}
