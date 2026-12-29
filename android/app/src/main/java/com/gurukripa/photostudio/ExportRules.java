package com.gurukripa.photostudio;

final class ExportRules {
    private ExportRules() { }
    static void validate(long bytes, int width, int height) {
        if(bytes <= 0 || bytes > 12L*1024*1024 || width <= 0 || height <= 0 || (long)width*height > 40_000_000L)
            throw new IllegalArgumentException("Image exceeds the server upload limit.");
    }
}
