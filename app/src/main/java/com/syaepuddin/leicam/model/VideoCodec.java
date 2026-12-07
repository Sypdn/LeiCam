package com.syaepuddin.leicam.model;

import android.media.MediaFormat;

import androidx.annotation.NonNull;

public enum VideoCodec {
    HEVC(MediaFormat.MIMETYPE_VIDEO_HEVC, "HEVC"),
    AVC(MediaFormat.MIMETYPE_VIDEO_AVC, "AVC");

    private final String mimeType;
    private final String label;

    VideoCodec(@NonNull String mimeType, @NonNull String label) {
        this.mimeType = mimeType;
        this.label = label;
    }

    @NonNull
    public String getMimeType() {
        return mimeType;
    }

    @NonNull
    public String getLabel() {
        return label;
    }
}
