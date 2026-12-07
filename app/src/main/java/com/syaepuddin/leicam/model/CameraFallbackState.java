package com.syaepuddin.leicam.model;

public enum CameraFallbackState {
    FULL_CAMERA2("CAM2 FULL"),
    SAFE_CAMERA2("CAM2 SAFE"),
    CAMERAX_EMERGENCY("CAMX EMRG");

    private final String shortLabel;

    CameraFallbackState(String shortLabel) {
        this.shortLabel = shortLabel;
    }

    public String getShortLabel() {
        return shortLabel;
    }
}
