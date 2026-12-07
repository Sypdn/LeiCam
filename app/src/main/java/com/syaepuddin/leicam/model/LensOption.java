package com.syaepuddin.leicam.model;

public final class LensOption {
    private final String id;
    private final String label;
    private final String equivMmLabel;
    private final String cameraId;
    private final float zoomRatio;
    private final boolean front;
    private final boolean supports4k60;
    private final boolean supports4k30;

    public LensOption(
            String id,
            String label,
            String equivMmLabel,
            String cameraId,
            float zoomRatio,
            boolean front,
            boolean supports4k60,
            boolean supports4k30
    ) {
        this.id = id;
        this.label = label;
        this.equivMmLabel = equivMmLabel;
        this.cameraId = cameraId;
        this.zoomRatio = zoomRatio;
        this.front = front;
        this.supports4k60 = supports4k60;
        this.supports4k30 = supports4k30;
    }

    public String getId() {
        return id;
    }

    public String getLabel() {
        return label;
    }

    public String getEquivMmLabel() {
        return equivMmLabel;
    }

    public String getCameraId() {
        return cameraId;
    }

    public float getZoomRatio() {
        return zoomRatio;
    }

    public boolean isFront() {
        return front;
    }

    public boolean supports4k60() {
        return supports4k60;
    }

    public boolean supports4k30() {
        return supports4k30;
    }
}
