package com.syaepuddin.leicam.camera;

import android.content.Context;
import android.graphics.ImageFormat;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.params.DynamicRangeProfiles;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.CamcorderProfile;
import android.media.EncoderProfiles;
import android.media.MediaRecorder;
import android.os.Build;
import android.util.Range;
import android.util.Size;
import android.util.SizeF;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.syaepuddin.leicam.model.CameraInfoModel;
import com.syaepuddin.leicam.model.LensOption;
import com.syaepuddin.leicam.model.VideoQualityOption;
import com.syaepuddin.leicam.util.RangefinderLogger;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class CapabilityRepository {
    private static final long MAX_FRAME_DURATION_60FPS_NS = 17_000_000L; // ~58.8+ fps tolerance
    private static final long MAX_FRAME_DURATION_30FPS_NS = 34_000_000L; // ~29.4+ fps tolerance

    private final Context appContext;
    private final CameraManager cameraManager;
    private final RangefinderLogger logger;
    private final Map<String, CameraInfoModel> cameraMap = new LinkedHashMap<>();
    private final Map<String, CameraInfoModel> physicalOnlyMap = new LinkedHashMap<>();

    public CapabilityRepository(@NonNull Context context, @NonNull RangefinderLogger logger) {
        this.appContext = context.getApplicationContext();
        this.cameraManager = (CameraManager) appContext.getSystemService(Context.CAMERA_SERVICE);
        this.logger = logger;
    }

    public synchronized void refresh() {
        cameraMap.clear();
        physicalOnlyMap.clear();
        if (cameraManager == null) {
            logger.e("CapabilityRepo", "CameraManager is null", null);
            return;
        }
        try {
            String[] ids = cameraManager.getCameraIdList();
            Set<String> allPhysicalIds = new LinkedHashSet<>();
            for (String id : ids) {
                CameraInfoModel model = inspectCamera(id);
                if (model != null) {
                    cameraMap.put(id, model);
                    allPhysicalIds.addAll(model.getPhysicalCameraIds());
                }
            }
            for (String physId : allPhysicalIds) {
                if (!cameraMap.containsKey(physId)) {
                    CameraInfoModel physModel = inspectCamera(physId);
                    if (physModel != null) {
                        physicalOnlyMap.put(physId, physModel);
                    }
                }
            }
            logger.i("CapabilityRepo", "Discovered " + cameraMap.size()
                    + " logical/openable cameras and " + physicalOnlyMap.size() + " physical-only cameras");
        } catch (Exception e) {
            logger.e("CapabilityRepo", "Failed to enumerate cameras", e);
        }
    }

    @Nullable
    public synchronized CameraInfoModel getCameraInfo(@NonNull String cameraId) {
        if (cameraMap.isEmpty()) {
            refresh();
        }
        CameraInfoModel info = cameraMap.get(cameraId);
        return info != null ? info : physicalOnlyMap.get(cameraId);
    }

    @NonNull
    public synchronized List<CameraInfoModel> getOpenableCameras() {
        if (cameraMap.isEmpty()) {
            refresh();
        }
        return new ArrayList<>(cameraMap.values());
    }

    @NonNull
    public synchronized List<LensOption> buildLensOptions() {
        if (cameraMap.isEmpty()) {
            refresh();
        }
        List<CameraInfoModel> backCameras = new ArrayList<>();
        CameraInfoModel frontCamera = null;
        for (CameraInfoModel model : cameraMap.values()) {
            if (model.getLensFacing() == CameraCharacteristics.LENS_FACING_BACK) {
                backCameras.add(model);
            } else if (model.getLensFacing() == CameraCharacteristics.LENS_FACING_FRONT && frontCamera == null) {
                frontCamera = model;
            }
        }

        List<LensOption> options = new ArrayList<>();
        if (!backCameras.isEmpty()) {
            // Main back camera: highest max JPEG resolution (or lowest ID tie-breaker)
            CameraInfoModel mainBack = Collections.max(backCameras, (a, b) -> {
                int cmp = Integer.compare(a.getMaxJpegPixels(), b.getMaxJpegPixels());
                if (cmp != 0) return cmp;
                return b.getCameraId().compareTo(a.getCameraId());
            });

            // Ultrawide back camera: back camera with smallest 35mm equivalent focal length (< 80% of main)
            CameraInfoModel ultraWide = null;
            int mainEq = mainBack.getEquivalentFocalLength35mm();
            float bestUwMetric = Float.MAX_VALUE;
            for (CameraInfoModel candidate : backCameras) {
                if (!candidate.getCameraId().equals(mainBack.getCameraId())) {
                    int candEq = candidate.getEquivalentFocalLength35mm();
                    float candFocal = candidate.getPrimaryFocalLengthMm();
                    float mainFocal = mainBack.getPrimaryFocalLengthMm();
                    boolean wider = (candEq > 0 && mainEq > 0 && candEq < mainEq * 0.8f)
                            || (candFocal > 0f && mainFocal > 0f && candFocal < mainFocal * 0.7f);
                    if (wider) {
                        float metric = candEq > 0 ? candEq : candFocal;
                        if (metric < bestUwMetric) {
                            bestUwMetric = metric;
                            ultraWide = candidate;
                        }
                    }
                }
            }

            if (ultraWide != null) {
                int uwMm = ultraWide.getEquivalentFocalLength35mm();
                options.add(new LensOption(
                        "0.6x",
                        "0.6x",
                        (uwMm > 0 ? uwMm + "mm" : "UW"),
                        ultraWide.getCameraId(),
                        1.0f,
                        false,
                        ultraWide.supports4k60(),
                        ultraWide.supports4k30()
                ));
            }

            int mainMm = mainBack.getEquivalentFocalLength35mm();
            String mainMmLabel = mainMm > 0 ? mainMm + "mm" : "24mm";
            options.add(new LensOption(
                    "1x",
                    "1x",
                    mainMmLabel,
                    mainBack.getCameraId(),
                    1.0f,
                    false,
                    mainBack.supports4k60(),
                    mainBack.supports4k30()
            ));

            Range<Float> zoomRange = mainBack.getZoomRatioRange();
            if (zoomRange != null && zoomRange.getUpper() >= 2.0f) {
                int zoomMm = mainMm > 0 ? mainMm * 2 : 48;
                options.add(new LensOption(
                        "2x",
                        "2x",
                        zoomMm + "mm",
                        mainBack.getCameraId(),
                        2.0f,
                        false,
                        mainBack.supports4k60(),
                        mainBack.supports4k30()
                ));
            }
        }

        if (frontCamera != null) {
            int frontMm = frontCamera.getEquivalentFocalLength35mm();
            options.add(new LensOption(
                    "front",
                    "SELFIE",
                    frontMm > 0 ? frontMm + "mm" : "FRONT",
                    frontCamera.getCameraId(),
                    1.0f,
                    true,
                    frontCamera.supports4k60(),
                    frontCamera.supports4k30()
            ));
        }
        return options;
    }

    @NonNull
    public synchronized List<VideoQualityOption> getVideoQualityOptions(@NonNull LensOption lens) {
        CameraInfoModel info = getCameraInfo(lens.getCameraId());
        List<VideoQualityOption> list = new ArrayList<>();
        if (info == null) {
            list.add(new VideoQualityOption(1920, 1080, 30, 16_000_000, "1080P 30", false));
            return list;
        }
        // Cap at 4K 60 fps. No 8K. Only expose options reported by HAL + CamcorderProfile.
        if (info.supports4k60()) {
            list.add(new VideoQualityOption(3840, 2160, 60, 60_000_000, "4K 60", false));
        }
        if (info.supports4k30()) {
            boolean downgraded = !info.supports4k60();
            String label = downgraded ? "4K 30 (NO 4K60)" : "4K 30";
            list.add(new VideoQualityOption(3840, 2160, 30, 42_000_000, label, downgraded));
        }
        if (info.supports4k24()) {
            list.add(new VideoQualityOption(3840, 2160, 24, 36_000_000, "4K 24", !info.supports4k60()));
        }
        if (info.supports1080p60()) {
            list.add(new VideoQualityOption(1920, 1080, 60, 24_000_000, "1080P 60", false));
        }
        if (info.supports1080p30()) {
            list.add(new VideoQualityOption(1920, 1080, 30, 16_000_000, "1080P 30", !info.supports4k60()));
        }
        if (info.supports720p30() || list.isEmpty()) {
            list.add(new VideoQualityOption(1280, 720, 30, 9_000_000, "720P 30", !info.supports4k60()));
        }
        return list;
    }

    @NonNull
    public synchronized Size choosePreviewSize4x3(@NonNull String cameraId, int maxWidth, int maxHeight) {
        CameraInfoModel info = getCameraInfo(cameraId);
        Size fallback = new Size(1440, 1080);
        if (info == null || info.getYuvSizes().isEmpty()) {
            return fallback;
        }
        Size best = null;
        int bestPixels = 0;
        for (Size s : info.getYuvSizes()) {
            int w = s.getWidth();
            int h = s.getHeight();
            if (w > maxWidth || h > maxHeight) {
                continue;
            }
            float ratio = (float) w / (float) h;
            if (Math.abs(ratio - (4f / 3f)) <= 0.03f) {
                int px = w * h;
                if (px > bestPixels) {
                    bestPixels = px;
                    best = s;
                }
            }
        }
        if (best != null) {
            return best;
        }
        // Fallback to largest <= 1920x1440
        for (Size s : info.getYuvSizes()) {
            if (s.getWidth() <= maxWidth && s.getHeight() <= maxHeight) {
                return s;
            }
        }
        return fallback;
    }

    @NonNull
    public synchronized Size chooseJpegSize(@NonNull String cameraId, boolean safeMode) {
        CameraInfoModel info = getCameraInfo(cameraId);
        if (info == null || info.getJpegSizes().isEmpty()) {
            return new Size(4000, 3000);
        }
        Size best4x3 = null;
        int bestPixels = 0;
        int maxPixelsCap = safeMode ? (12_500_000) : (20_000_000);
        for (Size s : info.getJpegSizes()) {
            int px = s.getWidth() * s.getHeight();
            if (px > maxPixelsCap) {
                continue;
            }
            float ratio = (float) s.getWidth() / (float) s.getHeight();
            if (Math.abs(ratio - (4f / 3f)) <= 0.03f && px > bestPixels) {
                bestPixels = px;
                best4x3 = s;
            }
        }
        if (best4x3 != null) {
            return best4x3;
        }
        return info.getJpegSizes().get(0);
    }

    @NonNull
    public DumpResult exportCapabilityDumpJson() throws JSONException, IOException {
        refresh();
        JSONObject root = new JSONObject();
        root.put("generatedAt", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(new Date()));
        root.put("deviceManufacturer", Build.MANUFACTURER);
        root.put("deviceModel", Build.MODEL);
        root.put("deviceHardware", Build.HARDWARE);
        root.put("androidVersion", Build.VERSION.RELEASE);
        root.put("sdkInt", Build.VERSION.SDK_INT);

        boolean anyBack4k60 = false;
        boolean anyBack4k30 = false;
        boolean front4k60 = false;
        boolean front4k30 = false;

        JSONArray logicalArray = new JSONArray();
        for (CameraInfoModel m : cameraMap.values()) {
            if (m.getLensFacing() == CameraCharacteristics.LENS_FACING_BACK) {
                if (m.supports4k60()) anyBack4k60 = true;
                if (m.supports4k30()) anyBack4k30 = true;
            } else if (m.getLensFacing() == CameraCharacteristics.LENS_FACING_FRONT) {
                if (m.supports4k60()) front4k60 = true;
                if (m.supports4k30()) front4k30 = true;
            }
            logicalArray.put(modelToJson(m));
        }

        JSONArray physicalOnlyArray = new JSONArray();
        for (CameraInfoModel m : physicalOnlyMap.values()) {
            physicalOnlyArray.put(modelToJson(m));
        }

        JSONObject videoSummary = new JSONObject();
        videoSummary.put("back4k60Available", anyBack4k60);
        videoSummary.put("back4k30Available", anyBack4k30);
        videoSummary.put("front4k60Available", front4k60);
        videoSummary.put("front4k30Available", front4k30);

        root.put("video4kSummary", videoSummary);
        root.put("logicalCameras", logicalArray);
        root.put("physicalOnlyCameras", physicalOnlyArray);

        String pretty = root.toString(2);
        File primaryFile = writeDumpFile(appContext.getFilesDir(), pretty);
        File extDir = appContext.getExternalFilesDir(null);
        if (extDir != null) {
            writeDumpFile(extDir, pretty);
        }
        logger.i("CapabilityRepo", "Wrote capability_dump.json (" + pretty.length() + " chars)");
        return new DumpResult(primaryFile, pretty);
    }

    @NonNull
    private File writeDumpFile(@NonNull File dir, @NonNull String content) throws IOException {
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        File out = new File(dir, "capability_dump.json");
        try (FileOutputStream fos = new FileOutputStream(out, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.flush();
        }
        return out;
    }

    @Nullable
    private CameraInfoModel inspectCamera(@NonNull String cameraId) {
        try {
            CameraCharacteristics chars = cameraManager.getCameraCharacteristics(cameraId);
            Set<String> physIds = chars.getPhysicalCameraIds();
            List<String> physList = new ArrayList<>(physIds);

            int[] caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES);
            boolean isLogical = false;
            if (caps != null) {
                for (int c : caps) {
                    if (c == CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) {
                        isLogical = true;
                        break;
                    }
                }
            }

            Integer facingObj = chars.get(CameraCharacteristics.LENS_FACING);
            int facing = facingObj != null ? facingObj : CameraCharacteristics.LENS_FACING_BACK;

            Integer hwObj = chars.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL);
            int hwLevel = hwObj != null ? hwObj : CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY;

            Integer orientObj = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
            int orientation = orientObj != null ? orientObj : 90;

            Integer tsSource = chars.get(CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE);
            boolean realtimeTs = tsSource != null
                    && tsSource == CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME;

            float[] focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
            float[] apertures = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
            SizeF sensorSize = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
            Float minFocusObj = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
            float minFocus = minFocusObj != null ? minFocusObj : 0f;

            Range<Integer> isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
            Range<Long> expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
            Range<Float> zoomRange = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE);

            Range<Integer>[] fpsArr = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            List<Range<Integer>> fpsList = fpsArr != null ? Arrays.asList(fpsArr) : Collections.emptyList();

            int[] videoStab = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES);
            int[] oisModes = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION);

            StreamConfigurationMap map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            List<Size> jpegSizes = getSortedSizes(map, ImageFormat.JPEG);
            List<Size> yuvSizes = getSortedSizes(map, ImageFormat.YUV_420_888);
            List<Size> rawSizes = getSortedSizes(map, ImageFormat.RAW_SENSOR);
            List<Size> videoSizes = getSortedVideoSizes(map);

            List<String> camcorderSummary = inspectCamcorderProfiles(cameraId);
            boolean hasStream4k = hasVideoSize(videoSizes, 3840, 2160);
            boolean hasStream1080 = hasVideoSize(videoSizes, 1920, 1080);
            boolean hasStream720 = hasVideoSize(videoSizes, 1280, 720);

            boolean stream4k60 = hasStream4k && isVideoFpsSupported(map, new Size(3840, 2160), 60, fpsList);
            boolean stream4k30 = hasStream4k && isVideoFpsSupported(map, new Size(3840, 2160), 30, fpsList);
            boolean hasExact24Fps = hasExactAeFpsRange(fpsList, 24);
            boolean stream4k24 = hasStream4k && hasExact24Fps && isVideoFpsSupported(map, new Size(3840, 2160), 24, fpsList);
            boolean stream1080p60 = hasStream1080 && isVideoFpsSupported(map, new Size(1920, 1080), 60, fpsList);
            boolean stream1080p30 = hasStream1080 && isVideoFpsSupported(map, new Size(1920, 1080), 30, fpsList);
            boolean stream720p30 = hasStream720 && isVideoFpsSupported(map, new Size(1280, 720), 30, fpsList);

            boolean profile4k60 = hasEncoderProfile(cameraId, 3840, 2160, 60);
            boolean profile4k30 = hasEncoderProfile(cameraId, 3840, 2160, 30);
            boolean profile1080p60 = hasEncoderProfile(cameraId, 1920, 1080, 60);
            boolean profile1080p30 = hasEncoderProfile(cameraId, 1920, 1080, 30);
            boolean profile720p30 = hasEncoderProfile(cameraId, 1280, 720, 30);

            boolean supports4k60 = hasStream4k && stream4k60 && profile4k60;
            boolean supports4k30 = hasStream4k && stream4k30 && profile4k30;
            boolean supports4k24 = hasStream4k && stream4k24 && profile4k30;
            boolean supports1080p60 = hasStream1080 && stream1080p60 && profile1080p60;
            boolean supports1080p30 = hasStream1080 && stream1080p30 && profile1080p30;
            boolean supports720p30 = hasStream720 && stream720p30 && profile720p30;

            List<String> drProfiles = new ArrayList<>();
            DynamicRangeProfiles drp = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES);
            if (drp != null) {
                for (long p : drp.getSupportedProfiles()) {
                    drProfiles.add(dynamicRangeProfileToString(p));
                }
            }

            return new CameraInfoModel(
                    cameraId,
                    isLogical,
                    physList,
                    facing,
                    hwLevel,
                    orientation,
                    realtimeTs,
                    focals,
                    apertures,
                    sensorSize,
                    minFocus,
                    isoRange,
                    expRange,
                    zoomRange,
                    fpsList,
                    caps,
                    videoStab,
                    oisModes,
                    jpegSizes,
                    yuvSizes,
                    rawSizes,
                    videoSizes,
                    supports4k60,
                    supports4k30,
                    supports4k24,
                    supports1080p60,
                    supports1080p30,
                    supports720p30,
                    drProfiles,
                    camcorderSummary
            );
        } catch (Exception e) {
            logger.w("CapabilityRepo", "Could not inspect camera " + cameraId + ": " + e.getMessage());
            return null;
        }
    }

    @NonNull
    private List<Size> getSortedSizes(@Nullable StreamConfigurationMap map, int format) {
        if (map == null) return Collections.emptyList();
        Size[] arr = map.getOutputSizes(format);
        if (arr == null) return Collections.emptyList();
        List<Size> list = new ArrayList<>(Arrays.asList(arr));
        list.sort(Comparator.comparingInt((Size s) -> s.getWidth() * s.getHeight()).reversed());
        return list;
    }

    @NonNull
    private List<Size> getSortedVideoSizes(@Nullable StreamConfigurationMap map) {
        if (map == null) return Collections.emptyList();
        Size[] arr = map.getOutputSizes(MediaRecorder.class);
        if (arr == null) return Collections.emptyList();
        List<Size> list = new ArrayList<>();
        for (Size s : arr) {
            // Cap video sizes at 4K UHD (3840x2160) — no 8K
            if (s.getWidth() <= 3840 && s.getHeight() <= 2160) {
                list.add(s);
            }
        }
        list.sort(Comparator.comparingInt((Size s) -> s.getWidth() * s.getHeight()).reversed());
        return list;
    }

    private boolean hasVideoSize(@NonNull List<Size> sizes, int w, int h) {
        for (Size s : sizes) {
            if (s.getWidth() == w && s.getHeight() == h) {
                return true;
            }
        }
        return false;
    }

    private boolean isVideoFpsSupported(
            @Nullable StreamConfigurationMap map,
            @NonNull Size target,
            int fps,
            @NonNull List<Range<Integer>> aeFpsRanges
    ) {
        if (map == null) return false;
        boolean hasAeFps = false;
        for (Range<Integer> r : aeFpsRanges) {
            if (r.getUpper() >= fps) {
                hasAeFps = true;
                break;
            }
        }
        if (!hasAeFps) {
            return false;
        }
        long maxDuration = fps >= 60 ? MAX_FRAME_DURATION_60FPS_NS : MAX_FRAME_DURATION_30FPS_NS;
        try {
            long minDuration = map.getOutputMinFrameDuration(MediaRecorder.class, target);
            if (minDuration > 0 && minDuration <= maxDuration) {
                return true;
            }
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        return false;
    }

    private static boolean hasExactAeFpsRange(@NonNull List<Range<Integer>> aeFpsRanges, int fps) {
        for (Range<Integer> r : aeFpsRanges) {
            if (r.getLower() == fps && r.getUpper() == fps) {
                return true;
            }
        }
        return false;
    }

    private boolean hasEncoderProfile(@NonNull String cameraId, int w, int h, int minFps) {
        int[] qualities = {
                CamcorderProfile.QUALITY_2160P,
                CamcorderProfile.QUALITY_1080P,
                CamcorderProfile.QUALITY_720P,
                CamcorderProfile.QUALITY_HIGH
        };
        for (int q : qualities) {
            try {
                EncoderProfiles ep = CamcorderProfile.getAll(cameraId, q);
                if (ep != null) {
                    for (EncoderProfiles.VideoProfile vp : ep.getVideoProfiles()) {
                        if (vp.getWidth() == w && vp.getHeight() == h && vp.getFrameRate() >= minFps) {
                            return true;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }
        // Also check legacy numeric CamcorderProfile for HALs that only populate legacy table
        try {
            int numericId = Integer.parseInt(cameraId);
            for (int q : qualities) {
                if (CamcorderProfile.hasProfile(numericId, q)) {
                    @SuppressWarnings("deprecation")
                    CamcorderProfile cp = CamcorderProfile.get(numericId, q);
                    if (cp != null && cp.videoFrameWidth == w && cp.videoFrameHeight == h && cp.videoFrameRate >= minFps) {
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @NonNull
    private List<String> inspectCamcorderProfiles(@NonNull String cameraId) {
        List<String> result = new ArrayList<>();
        int[] qualities = {
                CamcorderProfile.QUALITY_2160P,
                CamcorderProfile.QUALITY_1080P,
                CamcorderProfile.QUALITY_720P,
                CamcorderProfile.QUALITY_HIGH,
                CamcorderProfile.QUALITY_HIGH_SPEED_2160P,
                CamcorderProfile.QUALITY_HIGH_SPEED_1080P
        };
        String[] names = {
                "2160P", "1080P", "720P", "HIGH", "HS_2160P", "HS_1080P"
        };
        for (int i = 0; i < qualities.length; i++) {
            int q = qualities[i];
            String name = names[i];
            try {
                EncoderProfiles ep = CamcorderProfile.getAll(cameraId, q);
                if (ep != null && !ep.getVideoProfiles().isEmpty()) {
                    for (EncoderProfiles.VideoProfile vp : ep.getVideoProfiles()) {
                        result.add(name + ": " + vp.getWidth() + "x" + vp.getHeight()
                                + "@" + vp.getFrameRate() + "fps codec=" + vp.getMediaType()
                                + " bitrate=" + vp.getBitrate());
                    }
                    continue;
                }
            } catch (Exception ignored) {
            }
            try {
                int numericId = Integer.parseInt(cameraId);
                if (CamcorderProfile.hasProfile(numericId, q)) {
                    @SuppressWarnings("deprecation")
                    CamcorderProfile cp = CamcorderProfile.get(numericId, q);
                    if (cp != null) {
                        result.add(name + " (legacy): " + cp.videoFrameWidth + "x" + cp.videoFrameHeight
                                + "@" + cp.videoFrameRate + "fps codec=" + cp.videoCodec
                                + " bitrate=" + cp.videoBitRate);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    @NonNull
    private JSONObject modelToJson(@NonNull CameraInfoModel m) throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("cameraId", m.getCameraId());
        obj.put("isLogicalMultiCamera", m.isLogicalMultiCamera());
        obj.put("physicalCameraIds", new JSONArray(m.getPhysicalCameraIds()));
        obj.put("lensFacing", facingToString(m.getLensFacing()));
        obj.put("hardwareLevel", hwLevelToString(m.getHardwareLevel()));
        obj.put("sensorOrientation", m.getSensorOrientation());
        obj.put("minFocusDistance", m.getMinFocusDistance());
        obj.put("equivalent35mmFocalLength", m.getEquivalentFocalLength35mm());

        JSONArray focals = new JSONArray();
        for (float f : m.getFocalLengths()) focals.put(f);
        obj.put("focalLengthsMm", focals);

        JSONArray apertures = new JSONArray();
        for (float a : m.getApertures()) apertures.put(a);
        obj.put("apertures", apertures);

        if (m.getPhysicalSensorSize() != null) {
            obj.put("physicalSensorSizeMm", m.getPhysicalSensorSize().getWidth() + "x" + m.getPhysicalSensorSize().getHeight());
        }
        if (m.getIsoRange() != null) {
            obj.put("isoRange", m.getIsoRange().getLower() + ".." + m.getIsoRange().getUpper());
        }
        if (m.getExposureTimeRangeNs() != null) {
            obj.put("exposureTimeNsRange", m.getExposureTimeRangeNs().getLower() + ".." + m.getExposureTimeRangeNs().getUpper());
        }
        if (m.getZoomRatioRange() != null) {
            obj.put("zoomRatioRange", m.getZoomRatioRange().getLower() + ".." + m.getZoomRatioRange().getUpper());
        }

        JSONArray fpsArr = new JSONArray();
        for (Range<Integer> r : m.getAeFpsRanges()) {
            fpsArr.put("[" + r.getLower() + ", " + r.getUpper() + "]");
        }
        obj.put("aeTargetFpsRanges", fpsArr);

        JSONArray capsArr = new JSONArray();
        for (int c : m.getAvailableCapabilities()) {
            capsArr.put(capabilityToString(c));
        }
        obj.put("capabilities", capsArr);

        JSONArray stabArr = new JSONArray();
        for (int s : m.getVideoStabilizationModes()) {
            stabArr.put(videoStabToString(s));
        }
        obj.put("videoStabilizationModes", stabArr);

        JSONArray oisArr = new JSONArray();
        for (int o : m.getOpticalStabilizationModes()) {
            oisArr.put(o == CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON ? "OIS_ON" : "OIS_OFF");
        }
        obj.put("opticalStabilizationModes", oisArr);

        obj.put("dynamicRangeProfiles", new JSONArray(m.getDynamicRangeProfiles()));
        obj.put("camcorderProfiles", new JSONArray(m.getCamcorderProfiles()));
        obj.put("supports4k60", m.supports4k60());
        obj.put("supports4k30", m.supports4k30());
        obj.put("supports4k24", m.supports4k24());
        obj.put("supports1080p60", m.supports1080p60());
        obj.put("supports1080p30", m.supports1080p30());
        obj.put("supports720p30", m.supports720p30());

        JSONObject streams = new JSONObject();
        streams.put("JPEG", sizesToJson(m.getJpegSizes()));
        streams.put("YUV_420_888", sizesToJson(m.getYuvSizes()));
        streams.put("RAW_SENSOR", sizesToJson(m.getRawSizes()));
        streams.put("VIDEO_TARGET", sizesToJson(m.getVideoSizes()));
        obj.put("streamConfigurations", streams);

        return obj;
    }

    @NonNull
    private JSONArray sizesToJson(@NonNull List<Size> sizes) {
        JSONArray arr = new JSONArray();
        for (Size s : sizes) {
            arr.put(s.getWidth() + "x" + s.getHeight());
        }
        return arr;
    }

    @NonNull
    private static String facingToString(int facing) {
        switch (facing) {
            case CameraCharacteristics.LENS_FACING_FRONT:
                return "FRONT";
            case CameraCharacteristics.LENS_FACING_BACK:
                return "BACK";
            default:
                return "EXTERNAL";
        }
    }

    @NonNull
    private static String hwLevelToString(int level) {
        switch (level) {
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY:
                return "LEGACY";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED:
                return "LIMITED";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL:
                return "FULL";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3:
                return "LEVEL_3";
            case CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL:
                return "EXTERNAL";
            default:
                return "UNKNOWN(" + level + ")";
        }
    }

    @NonNull
    private static String videoStabToString(int mode) {
        switch (mode) {
            case CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF:
                return "OFF";
            case CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON:
                return "ON";
            case CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION:
                return "PREVIEW_STABILIZATION";
            default:
                return "MODE_" + mode;
        }
    }

    @NonNull
    private static String capabilityToString(int cap) {
        switch (cap) {
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE:
                return "BACKWARD_COMPATIBLE";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR:
                return "MANUAL_SENSOR";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING:
                return "MANUAL_POST_PROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW:
                return "RAW";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING:
                return "PRIVATE_REPROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_READ_SENSOR_SETTINGS:
                return "READ_SENSOR_SETTINGS";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE:
                return "BURST_CAPTURE";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING:
                return "YUV_REPROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DEPTH_OUTPUT:
                return "DEPTH_OUTPUT";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_CONSTRAINED_HIGH_SPEED_VIDEO:
                return "CONSTRAINED_HIGH_SPEED_VIDEO";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MOTION_TRACKING:
                return "MOTION_TRACKING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA:
                return "LOGICAL_MULTI_CAMERA";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MONOCHROME:
                return "MONOCHROME";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_SECURE_IMAGE_DATA:
                return "SECURE_IMAGE_DATA";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_SYSTEM_CAMERA:
                return "SYSTEM_CAMERA";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_OFFLINE_PROCESSING:
                return "OFFLINE_PROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_ULTRA_HIGH_RESOLUTION_SENSOR:
                return "ULTRA_HIGH_RESOLUTION_SENSOR";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_REMOSAIC_REPROCESSING:
                return "REMOSAIC_REPROCESSING";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT:
                return "DYNAMIC_RANGE_TEN_BIT";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_STREAM_USE_CASE:
                return "STREAM_USE_CASE";
            case CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_COLOR_SPACE_PROFILES:
                return "COLOR_SPACE_PROFILES";
            default:
                return "CAP_" + cap;
        }
    }

    @NonNull
    private static String dynamicRangeProfileToString(long profile) {
        if (profile == DynamicRangeProfiles.STANDARD) return "STANDARD";
        if (profile == DynamicRangeProfiles.HLG10) return "HLG10";
        if (profile == DynamicRangeProfiles.HDR10) return "HDR10";
        if (profile == DynamicRangeProfiles.HDR10_PLUS) return "HDR10_PLUS";
        if (profile == DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF) return "DOLBY_VISION_10B_HDR_REF";
        if (profile == DynamicRangeProfiles.DOLBY_VISION_10B_HDR_REF_PO) return "DOLBY_VISION_10B_HDR_REF_PO";
        if (profile == DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM) return "DOLBY_VISION_10B_HDR_OEM";
        if (profile == DynamicRangeProfiles.DOLBY_VISION_10B_HDR_OEM_PO) return "DOLBY_VISION_10B_HDR_OEM_PO";
        if (profile == DynamicRangeProfiles.DOLBY_VISION_8B_HDR_REF) return "DOLBY_VISION_8B_HDR_REF";
        if (profile == DynamicRangeProfiles.DOLBY_VISION_8B_HDR_REF_PO) return "DOLBY_VISION_8B_HDR_REF_PO";
        if (profile == DynamicRangeProfiles.DOLBY_VISION_8B_HDR_OEM) return "DOLBY_VISION_8B_HDR_OEM";
        if (profile == DynamicRangeProfiles.DOLBY_VISION_8B_HDR_OEM_PO) return "DOLBY_VISION_8B_HDR_OEM_PO";
        return "PROFILE_" + profile;
    }

    public static final class DumpResult {
        @NonNull public final File file;
        @NonNull public final String jsonContent;

        public DumpResult(@NonNull File file, @NonNull String jsonContent) {
            this.file = file;
            this.jsonContent = jsonContent;
        }
    }
}
