package com.syaepuddin.leicam.model;

import android.hardware.camera2.CameraMetadata;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;

import java.util.Collections;
import java.util.List;

public final class CameraInfoModel {
    private final String cameraId;
    private final boolean logicalMultiCamera;
    private final List<String> physicalCameraIds;
    private final int lensFacing;
    private final int hardwareLevel;
    private final int sensorOrientation;
    private final boolean realtimeTimestampSource;
    private final float[] focalLengths;
    private final float[] apertures;
    private final SizeF physicalSensorSize;
    private final float minFocusDistance;
    private final Range<Integer> isoRange;
    private final Range<Long> exposureTimeRangeNs;
    private final Range<Float> zoomRatioRange;
    private final List<Range<Integer>> aeFpsRanges;
    private final int[] availableCapabilities;
    private final int[] videoStabilizationModes;
    private final int[] opticalStabilizationModes;
    private final List<Size> jpegSizes;
    private final List<Size> yuvSizes;
    private final List<Size> rawSizes;
    private final List<Size> videoSizes;
    private final boolean supports4k60;
    private final boolean supports4k30;
    private final boolean supports4k24;
    private final boolean supports1080p60;
    private final boolean supports1080p30;
    private final boolean supports720p30;
    private final List<String> dynamicRangeProfiles;
    private final List<String> camcorderProfiles;

    public CameraInfoModel(
            String cameraId,
            boolean logicalMultiCamera,
            List<String> physicalCameraIds,
            int lensFacing,
            int hardwareLevel,
            int sensorOrientation,
            boolean realtimeTimestampSource,
            float[] focalLengths,
            float[] apertures,
            SizeF physicalSensorSize,
            float minFocusDistance,
            Range<Integer> isoRange,
            Range<Long> exposureTimeRangeNs,
            Range<Float> zoomRatioRange,
            List<Range<Integer>> aeFpsRanges,
            int[] availableCapabilities,
            int[] videoStabilizationModes,
            int[] opticalStabilizationModes,
            List<Size> jpegSizes,
            List<Size> yuvSizes,
            List<Size> rawSizes,
            List<Size> videoSizes,
            boolean supports4k60,
            boolean supports4k30,
            boolean supports4k24,
            boolean supports1080p60,
            boolean supports1080p30,
            boolean supports720p30,
            List<String> dynamicRangeProfiles,
            List<String> camcorderProfiles
    ) {
        this.cameraId = cameraId;
        this.logicalMultiCamera = logicalMultiCamera;
        this.physicalCameraIds = Collections.unmodifiableList(physicalCameraIds);
        this.lensFacing = lensFacing;
        this.hardwareLevel = hardwareLevel;
        this.sensorOrientation = sensorOrientation;
        this.realtimeTimestampSource = realtimeTimestampSource;
        this.focalLengths = focalLengths != null ? focalLengths : new float[0];
        this.apertures = apertures != null ? apertures : new float[0];
        this.physicalSensorSize = physicalSensorSize;
        this.minFocusDistance = minFocusDistance;
        this.isoRange = isoRange;
        this.exposureTimeRangeNs = exposureTimeRangeNs;
        this.zoomRatioRange = zoomRatioRange;
        this.aeFpsRanges = Collections.unmodifiableList(aeFpsRanges);
        this.availableCapabilities = availableCapabilities != null ? availableCapabilities : new int[0];
        this.videoStabilizationModes = videoStabilizationModes != null ? videoStabilizationModes : new int[0];
        this.opticalStabilizationModes = opticalStabilizationModes != null ? opticalStabilizationModes : new int[0];
        this.jpegSizes = Collections.unmodifiableList(jpegSizes);
        this.yuvSizes = Collections.unmodifiableList(yuvSizes);
        this.rawSizes = Collections.unmodifiableList(rawSizes);
        this.videoSizes = Collections.unmodifiableList(videoSizes);
        this.supports4k60 = supports4k60;
        this.supports4k30 = supports4k30;
        this.supports4k24 = supports4k24;
        this.supports1080p60 = supports1080p60;
        this.supports1080p30 = supports1080p30;
        this.supports720p30 = supports720p30;
        this.dynamicRangeProfiles = Collections.unmodifiableList(dynamicRangeProfiles);
        this.camcorderProfiles = Collections.unmodifiableList(camcorderProfiles);
    }

    public String getCameraId() { return cameraId; }
    public boolean isLogicalMultiCamera() { return logicalMultiCamera; }
    public List<String> getPhysicalCameraIds() { return physicalCameraIds; }
    public int getLensFacing() { return lensFacing; }
    public int getHardwareLevel() { return hardwareLevel; }
    public int getSensorOrientation() { return sensorOrientation; }
    public boolean isRealtimeTimestampSource() { return realtimeTimestampSource; }
    public float[] getFocalLengths() { return focalLengths; }
    public float[] getApertures() { return apertures; }
    public SizeF getPhysicalSensorSize() { return physicalSensorSize; }
    public float getMinFocusDistance() { return minFocusDistance; }
    public Range<Integer> getIsoRange() { return isoRange; }
    public Range<Long> getExposureTimeRangeNs() { return exposureTimeRangeNs; }
    public Range<Float> getZoomRatioRange() { return zoomRatioRange; }
    public List<Range<Integer>> getAeFpsRanges() { return aeFpsRanges; }
    public int[] getAvailableCapabilities() { return availableCapabilities; }
    public int[] getVideoStabilizationModes() { return videoStabilizationModes; }
    public int[] getOpticalStabilizationModes() { return opticalStabilizationModes; }
    public List<Size> getJpegSizes() { return jpegSizes; }
    public List<Size> getYuvSizes() { return yuvSizes; }
    public List<Size> getRawSizes() { return rawSizes; }
    public List<Size> getVideoSizes() { return videoSizes; }
    public boolean supports4k60() { return supports4k60; }
    public boolean supports4k30() { return supports4k30; }
    public boolean supports4k24() { return supports4k24; }
    public boolean supports1080p60() { return supports1080p60; }
    public boolean supports1080p30() { return supports1080p30; }
    public boolean supports720p30() { return supports720p30; }
    public List<String> getDynamicRangeProfiles() { return dynamicRangeProfiles; }
    public List<String> getCamcorderProfiles() { return camcorderProfiles; }

    public boolean supportsVideoStabilization() {
        for (int mode : videoStabilizationModes) {
            if (mode == CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    || mode == CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION) {
                return true;
            }
        }
        return false;
    }

    public int getMaxJpegPixels() {
        int max = 0;
        for (Size s : jpegSizes) {
            int px = s.getWidth() * s.getHeight();
            if (px > max) max = px;
        }
        return max;
    }

    public float getPrimaryFocalLengthMm() {
        return focalLengths.length > 0 ? focalLengths[0] : 0f;
    }

    public float getPrimaryAperture() {
        return apertures.length > 0 ? apertures[0] : 0f;
    }

    public int getEquivalentFocalLength35mm() {
        if (physicalSensorSize == null || focalLengths.length == 0) {
            return 0;
        }
        float w = physicalSensorSize.getWidth();
        float h = physicalSensorSize.getHeight();
        float diag = (float) Math.sqrt(w * w + h * h);
        if (diag <= 0.1f) {
            return 0;
        }
        return Math.round(focalLengths[0] * (43.27f / diag));
    }
}
