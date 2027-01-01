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
    static String defaultQr(String designId) {
        String id=validate(designId);
        if(id.isEmpty())throw new IllegalArgumentException("Enter a Design ID before adding a QR code.");
        return id+"_default";
    }
    static String codeContent(String code,String prefix) {
        String p=prefix==null?"":prefix, value=code==null?"":code;
        if(p.length()>30 || p.chars().anyMatch(c->c<32 || c==127))throw new IllegalArgumentException("QR prefix is invalid.");
        String result=p+value;
        if(value.trim().isEmpty() || result.codePointCount(0,result.length())>160 || result.chars().anyMatch(c->c<32 || c==127))throw new IllegalArgumentException("QR code must be 1 to 160 characters without control characters.");
        return result;
    }
}
