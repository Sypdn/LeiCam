package com.syaepuddin.leicam.model;

public final class VideoQualityOption {
    private final int width;
    private final int height;
    private final int fps;
    private final int bitrate;
    private final String label;
    private final boolean downgradedFrom4k60;

    public VideoQualityOption(
            int width,
            int height,
            int fps,
            int bitrate,
            String label,
            boolean downgradedFrom4k60
    ) {
        this.width = width;
        this.height = height;
        this.fps = fps;
        this.bitrate = bitrate;
        this.label = label;
        this.downgradedFrom4k60 = downgradedFrom4k60;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public int getFps() {
        return fps;
    }

    public int getBitrate() {
        return bitrate;
    }

    public String getLabel() {
        return label;
    }

    public boolean isDowngradedFrom4k60() {
        return downgradedFrom4k60;
    }
}
