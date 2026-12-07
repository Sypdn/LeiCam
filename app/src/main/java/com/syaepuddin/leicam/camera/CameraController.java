package com.syaepuddin.leicam.camera;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.MeteringRectangle;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.view.PreviewView;
import androidx.lifecycle.LifecycleOwner;

import com.syaepuddin.leicam.model.CameraFallbackState;
import com.syaepuddin.leicam.model.CameraInfoModel;
import com.syaepuddin.leicam.model.CaptureMode;
import com.syaepuddin.leicam.model.LensOption;
import com.syaepuddin.leicam.model.ThermalLevel;
import com.syaepuddin.leicam.model.VideoQualityOption;
import com.syaepuddin.leicam.storage.MediaStoreSaver;
import com.syaepuddin.leicam.util.CameraThread;
import com.syaepuddin.leicam.util.PermissionHelper;
import com.syaepuddin.leicam.util.RangefinderLogger;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

public final class CameraController {
    public interface Listener {
        void onCameraOpened(@NonNull LensOption lens, @NonNull Size previewSize, int sensorOrientation, boolean front);
        void onLensZoomUpdated(@NonNull LensOption lens);
        void onCameraClosed();
        void onExifUpdate(@NonNull String exifSummary);
        void onStatusBanner(@Nullable String message);
        void onFallbackStateChanged(@NonNull CameraFallbackState state);
        void onThermalLevelChanged(@NonNull ThermalLevel level);
        void onVideoQualityChanged(@NonNull VideoQualityOption quality);
        void onRecordingStateChanged(boolean recording);
        void onMediaSaved(@NonNull Uri uri);
        void onError(@NonNull String userMessage);
    }

    private static final long LOCK_TIMEOUT_MS = 2500L;
    private static final int MAX_REOPEN_ATTEMPTS = 3;
    private static final long REOPEN_DELAY_MS = 200L;

    private final Context appContext;
    private final CameraManager cameraManager;
    private final RangefinderLogger logger;
    private final CapabilityRepository capabilityRepository;
    private final ThermalGuard thermalGuard;
    private final FallbackController fallbackController;
    private final SessionManager sessionManager;
    private final CaptureEngine captureEngine;
    private final VideoEngine videoEngine;
    private final CameraXEmergencyEngine cameraXEmergencyEngine;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Semaphore openCloseLock = new Semaphore(1);

    @Nullable private CameraThread cameraThread;
    @Nullable private CameraDevice cameraDevice;
    @Nullable private SurfaceTexture surfaceTexture;
    @Nullable private Surface previewSurface;
    @Nullable private Surface recorderSurface;
    @Nullable private Listener listener;

    @Nullable private LifecycleOwner emergencyLifecycleOwner;
    @Nullable private PreviewView emergencyPreviewView;

    @Nullable private LensOption currentLens;
    @Nullable private VideoQualityOption currentVideoQuality;
    private CaptureMode currentMode = CaptureMode.PHOTO;
    private int deviceRotationDegrees = 0;

    private int reopenAttempt = 0;
    private volatile boolean started = false;
    private boolean openingInProgress = false;
    private long lastExifDispatchMs = 0L;

    public CameraController(
            @NonNull Context context,
            @NonNull RangefinderLogger logger,
            @NonNull CapabilityRepository capabilityRepository,
            @NonNull MediaStoreSaver mediaStoreSaver
    ) {
        this.appContext = context.getApplicationContext();
        this.cameraManager = (CameraManager) appContext.getSystemService(Context.CAMERA_SERVICE);
        this.logger = logger;
        this.capabilityRepository = capabilityRepository;
        this.thermalGuard = new ThermalGuard(appContext, logger);
        this.fallbackController = new FallbackController(logger);
        this.sessionManager = new SessionManager(logger);
        this.captureEngine = new CaptureEngine(mediaStoreSaver, logger);
        this.videoEngine = new VideoEngine(appContext, mediaStoreSaver, logger);
        this.cameraXEmergencyEngine = new CameraXEmergencyEngine(appContext, logger);
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public void attachEmergencyTargets(@NonNull LifecycleOwner owner, @NonNull PreviewView previewView) {
        this.emergencyLifecycleOwner = owner;
        this.emergencyPreviewView = previewView;
    }

    public void setDeviceRotationDegrees(int rotationDegrees) {
        this.deviceRotationDegrees = rotationDegrees;
    }

    @NonNull
    public CameraFallbackState getFallbackState() {
        return fallbackController.getCurrentState();
    }

    @NonNull
    public ThermalLevel getThermalLevel() {
        return thermalGuard.getCurrentLevel();
    }

    @Nullable
    public LensOption getCurrentLens() {
        return currentLens;
    }

    @Nullable
    public VideoQualityOption getCurrentVideoQuality() {
        return currentVideoQuality;
    }

    public boolean isRecording() {
        return videoEngine.isRecording() || cameraXEmergencyEngine.isRecording();
    }

    public void start(
            @NonNull SurfaceTexture texture,
            @NonNull LensOption lens,
            @NonNull CaptureMode mode,
            @Nullable VideoQualityOption videoQuality
    ) {
        if (started
                && this.surfaceTexture == texture
                && this.currentLens != null
                && this.currentLens.getCameraId().equals(lens.getCameraId())
                && cameraThread != null) {
            return;
        }
        this.surfaceTexture = texture;
        this.currentLens = lens;
        this.currentMode = mode;
        this.currentVideoQuality = selectInitialVideoQuality(lens, videoQuality);
        this.started = true;
        this.reopenAttempt = 0;

        if (cameraThread == null) {
            cameraThread = new CameraThread("RangefinderCamThread");
        }
        CameraThread thread = cameraThread;
        thermalGuard.start(thread.getExecutor(), this::handleThermalChanged);
        thread.post(() -> {
            if (fallbackController.getCurrentState() == CameraFallbackState.CAMERAX_EMERGENCY) {
                startCameraXEmergency();
            } else {
                openCameraInternal(lens);
            }
        });
    }

    public void stop() {
        started = false;
        thermalGuard.stop();
        CameraThread thread = cameraThread;
        if (thread == null) {
            cameraXEmergencyEngine.stop();
            return;
        }
        final Semaphore stopDone = new Semaphore(0);
        thread.post(() -> {
            try {
                if (videoEngine.isRecording()) {
                    videoEngine.stopRecording(true, new VideoEngine.RecordingCallback() {
                        @Override
                        public void onRecordingSaved(@NonNull Uri uri) {
                            notifyMediaSaved(uri);
                        }

                        @Override
                        public void onRecordingError(@NonNull String message) {
                            notifyBanner(message);
                        }
                    });
                }
                closeCameraInternal();
            } finally {
                stopDone.release();
            }
        });
        try {
            if (!stopDone.tryAcquire(LOCK_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                logger.w("CameraController", "Timed out waiting for camera close on stop");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        mainHandler.post(cameraXEmergencyEngine::stop);
        thread.quitSafely();
        cameraThread = null;
    }

    public void switchLens(@NonNull LensOption newLens) {
        if (!started || cameraThread == null) {
            currentLens = newLens;
            return;
        }
        if (isRecording()) {
            notifyBanner("Stop recording before switching lens");
            return;
        }
        LensOption prev = currentLens;
        currentLens = newLens;
        currentVideoQuality = selectInitialVideoQuality(newLens, null);
        notifyVideoQualityChanged(currentVideoQuality);

        if (fallbackController.getCurrentState() == CameraFallbackState.CAMERAX_EMERGENCY) {
            mainHandler.post(this::startCameraXEmergency);
            return;
        }

        cameraThread.post(() -> {
            if (prev != null
                    && prev.getCameraId().equals(newLens.getCameraId())
                    && cameraDevice != null
                    && sessionManager.getActiveSession() != null) {
                // Same physical/logical camera ID (e.g. 1x <-> 2x crop): keep single long-lived session!
                logger.i("CameraController", "Switching zoom ratio on existing session -> " + newLens.getZoomRatio());
                startRepeatingPreview(cameraDevice, sessionManager.getActiveSession(), newLens, false);
                mainHandler.post(() -> {
                    if (listener != null) listener.onLensZoomUpdated(newLens);
                });
                return;
            }
            closeCameraInternal();
            reopenAttempt = 0;
            openCameraInternal(newLens);
        });
    }

    public void setCaptureMode(@NonNull CaptureMode mode) {
        this.currentMode = mode;
        if (!started || cameraThread == null) return;
        if (isRecording()) return;
        if (fallbackController.getCurrentState() == CameraFallbackState.CAMERAX_EMERGENCY) return;

        cameraThread.post(() -> {
            if (cameraDevice != null && sessionManager.getActiveSession() != null && currentLens != null) {
                startRepeatingPreview(cameraDevice, sessionManager.getActiveSession(), currentLens, false);
            }
        });
    }

    public void setVideoQuality(@NonNull VideoQualityOption quality) {
        if (thermalGuard.getCurrentLevel() == ThermalLevel.SEVERE && quality.getFps() > 30) {
            notifyBanner("Thermal SEVERE: capped at 30 fps");
            return;
        }
        this.currentVideoQuality = quality;
        notifyVideoQualityChanged(quality);
    }

    public void capturePhoto(@Nullable CaptureEngine.CaptureListener customListener) {
        if (!started) return;
        if (fallbackController.getCurrentState() == CameraFallbackState.CAMERAX_EMERGENCY) {
            mainHandler.post(() -> cameraXEmergencyEngine.capturePhoto(new CameraXEmergencyEngine.Callback() {
                @Override public void onReady() {}
                @Override public void onPhotoSaved(@NonNull Uri uri) {
                    notifyMediaSaved(uri);
                    if (customListener != null) customListener.onCaptureSaved(uri);
                }
                @Override public void onVideoSaved(@NonNull Uri uri) {}
                @Override public void onError(@NonNull String message) {
                    notifyError(message);
                    if (customListener != null) customListener.onCaptureFailed(message);
                }
            }));
            return;
        }

        if (cameraThread == null) return;
        cameraThread.post(() -> {
            CameraDevice dev = cameraDevice;
            CameraCaptureSession session = sessionManager.getActiveSession();
            LensOption lens = currentLens;
            if (dev == null || session == null || lens == null) {
                if (customListener != null) customListener.onCaptureFailed("Camera not ready");
                return;
            }
            CameraInfoModel info = capabilityRepository.getCameraInfo(lens.getCameraId());
            int orientation = computeJpegOrientation(info, deviceRotationDegrees);
            boolean supportsZoom = info != null && info.getZoomRatioRange() != null;
            captureEngine.captureStill(
                    dev,
                    session,
                    cameraThread.getHandler(),
                    orientation,
                    lens.getZoomRatio(),
                    supportsZoom,
                    new CaptureEngine.CaptureListener() {
                        @Override
                        public void onCaptureSaved(@NonNull Uri uri) {
                            notifyMediaSaved(uri);
                            if (customListener != null) customListener.onCaptureSaved(uri);
                        }

                        @Override
                        public void onCaptureFailed(@NonNull String message) {
                            notifyBanner(message);
                            if (customListener != null) customListener.onCaptureFailed(message);
                        }
                    }
            );
        });
    }

    public void toggleVideoRecording() {
        if (!started) return;
        if (fallbackController.getCurrentState() == CameraFallbackState.CAMERAX_EMERGENCY) {
            boolean audio = PermissionHelper.hasAudioPermission(appContext);
            mainHandler.post(() -> {
                if (cameraXEmergencyEngine.isRecording()) {
                    cameraXEmergencyEngine.stopVideo();
                    notifyRecordingState(false);
                } else {
                    cameraXEmergencyEngine.startVideo(audio, new CameraXEmergencyEngine.Callback() {
                        @Override public void onReady() {}
                        @Override public void onPhotoSaved(@NonNull Uri uri) {}
                        @Override public void onVideoSaved(@NonNull Uri uri) {
                            notifyMediaSaved(uri);
                            notifyRecordingState(false);
                        }
                        @Override public void onError(@NonNull String message) {
                            notifyRecordingState(false);
                            notifyError(message);
                        }
                    });
                    notifyRecordingState(true);
                }
            });
            return;
        }

        if (cameraThread == null) return;
        cameraThread.post(() -> {
            if (videoEngine.isRecording()) {
                stopVideoInternal(true);
            } else {
                startVideoInternal();
            }
        });
    }

    public void triggerTapToFocus(float normX, float normY) {
        if (!started || cameraThread == null) return;
        if (fallbackController.getCurrentState() == CameraFallbackState.CAMERAX_EMERGENCY) return;

        cameraThread.post(() -> {
            CameraDevice dev = cameraDevice;
            CameraCaptureSession session = sessionManager.getActiveSession();
            LensOption lens = currentLens;
            if (dev == null || session == null || lens == null) return;

            CameraInfoModel info = capabilityRepository.getCameraInfo(lens.getCameraId());
            if (info == null) return;

            try {
                CameraCharacteristics chars = cameraManager.getCameraCharacteristics(lens.getCameraId());
                android.graphics.Rect activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
                Integer maxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF);
                if (activeArray == null || maxAfRegions == null || maxAfRegions <= 0) {
                    return;
                }
                int cx = Math.round(Math.max(0f, Math.min(1f, normX)) * activeArray.width());
                int cy = Math.round(Math.max(0f, Math.min(1f, normY)) * activeArray.height());
                int half = Math.max(80, Math.min(activeArray.width(), activeArray.height()) / 10);
                int left = Math.max(0, cx - half);
                int top = Math.max(0, cy - half);
                int right = Math.min(activeArray.width(), cx + half);
                int bottom = Math.min(activeArray.height(), cy + half);

                MeteringRectangle rect = new MeteringRectangle(left, top, right - left, bottom - top, 800);
                CaptureRequest.Builder builder = dev.createCaptureRequest(
                        videoEngine.isRecording() ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW
                );
                addActivePreviewTargets(builder, videoEngine.isRecording());
                applyCommonRequestParams(builder, info, lens, videoEngine.isRecording());
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, new MeteringRectangle[]{rect});
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, new MeteringRectangle[]{rect});
                builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
                session.capture(builder.build(), null, cameraThread.getHandler());

                // Resume continuous AF repeating
                startRepeatingPreview(dev, session, lens, videoEngine.isRecording());
            } catch (Exception e) {
                logger.w("CameraController", "Tap-to-focus ignored: " + e.getMessage());
            }
        });
    }

    @SuppressLint("MissingPermission")
    private void openCameraInternal(@NonNull LensOption lens) {
        if (!started || !PermissionHelper.hasCameraPermission(appContext) || cameraManager == null || cameraThread == null) {
            return;
        }
        if (cameraDevice != null || openingInProgress) {
            logger.i("CameraController", "Skip duplicate openCameraInternal for cameraId=" + lens.getCameraId());
            return;
        }
        try {
            if (!openCloseLock.tryAcquire(LOCK_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                logger.e("CameraController", "Timeout acquiring camera lock before open", null);
                handlePipelineFailure("Camera lock timeout on open");
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }

        openingInProgress = true;
        try {
            logger.i("CameraController", "Opening cameraId=" + lens.getCameraId()
                    + " tier=" + fallbackController.getCurrentState().name());
            cameraManager.openCamera(
                    lens.getCameraId(),
                    cameraThread.getExecutor(),
                    new CameraDevice.StateCallback() {
                        @Override
                        public void onOpened(@NonNull CameraDevice camera) {
                            openingInProgress = false;
                            if (!started) {
                                closeDeviceSafely(camera);
                                if (openCloseLock.availablePermits() == 0) openCloseLock.release();
                                mainHandler.post(() -> {
                                    if (listener != null) listener.onCameraClosed();
                                });
                                return;
                            }
                            cameraDevice = camera;
                            reopenAttempt = 0;
                            if (openCloseLock.availablePermits() == 0) openCloseLock.release();
                            configurePhotoSession(camera, lens);
                        }

                        @Override
                        public void onDisconnected(@NonNull CameraDevice camera) {
                            openingInProgress = false;
                            logger.w("CameraController", "Camera disconnected: " + camera.getId());
                            closeDeviceSafely(camera);
                            if (cameraDevice == camera) cameraDevice = null;
                            if (openCloseLock.availablePermits() == 0) openCloseLock.release();
                            scheduleReopen("Camera disconnected");
                        }

                        @Override
                        public void onError(@NonNull CameraDevice camera, int error) {
                            openingInProgress = false;
                            logger.e("CameraController", "Camera onError code=" + error + " id=" + camera.getId(), null);
                            closeDeviceSafely(camera);
                            if (cameraDevice == camera) cameraDevice = null;
                            if (openCloseLock.availablePermits() == 0) openCloseLock.release();
                            scheduleReopen("Camera error code " + error);
                        }
                    }
            );
        } catch (CameraAccessException | SecurityException | IllegalArgumentException e) {
            openingInProgress = false;
            if (openCloseLock.availablePermits() == 0) openCloseLock.release();
            logger.e("CameraController", "openCamera threw", e);
            scheduleReopen("openCamera exception: " + e.getMessage());
        }
    }

    private void closeCameraInternal() {
        boolean acquired = false;
        if (!openingInProgress) {
            try {
                acquired = openCloseLock.tryAcquire(LOCK_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (!acquired) {
                    logger.w("CameraController", "Timed out waiting for openCloseLock in closeCameraInternal");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        try {
            sessionManager.closeSession();
            videoEngine.releaseRecorderOnly();
            captureEngine.close();
            if (cameraDevice != null) {
                closeDeviceSafely(cameraDevice);
                cameraDevice = null;
            }
            if (previewSurface != null) {
                previewSurface.release();
                previewSurface = null;
            }
            recorderSurface = null;
            if (!openingInProgress) {
                mainHandler.post(() -> {
                    if (listener != null) listener.onCameraClosed();
                });
            }
        } finally {
            if (acquired && openCloseLock.availablePermits() == 0) {
                openCloseLock.release();
            }
        }
    }

    private void configurePhotoSession(@NonNull CameraDevice device, @NonNull LensOption lens) {
        if (!started || surfaceTexture == null || cameraThread == null) return;
        boolean safeMode = fallbackController.getCurrentState() == CameraFallbackState.SAFE_CAMERA2;
        Size previewSize = capabilityRepository.choosePreviewSize4x3(
                lens.getCameraId(),
                safeMode ? 1280 : 1920,
                safeMode ? 960 : 1440
        );
        Size jpegSize = capabilityRepository.chooseJpegSize(lens.getCameraId(), safeMode);

        surfaceTexture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
        if (previewSurface != null) {
            previewSurface.release();
        }
        previewSurface = new Surface(surfaceTexture);
        Surface jpegSurface = captureEngine.prepare(jpegSize, cameraThread.getHandler());

        String sig = "PHOTO:" + previewSize.getWidth() + "x" + previewSize.getHeight()
                + ":" + jpegSize.getWidth() + "x" + jpegSize.getHeight()
                + ":" + fallbackController.getCurrentState().name();
        SessionManager.SessionKey key = new SessionManager.SessionKey(lens.getCameraId(), sig);

        sessionManager.ensureSession(
                device,
                key,
                Arrays.asList(previewSurface, jpegSurface),
                cameraThread.getExecutor(),
                new SessionManager.SessionCallback() {
                    @Override
                    public void onSessionReady(@NonNull CameraCaptureSession session, boolean reused) {
                        fallbackController.recordSuccess();
                        startRepeatingPreview(device, session, lens, false);
                        CameraInfoModel info = capabilityRepository.getCameraInfo(lens.getCameraId());
                        int sensorOrientation = info != null ? info.getSensorOrientation() : 90;
                        mainHandler.post(() -> {
                            if (listener != null) {
                                listener.onFallbackStateChanged(fallbackController.getCurrentState());
                                listener.onCameraOpened(lens, previewSize, sensorOrientation, lens.isFront());
                            }
                        });
                    }

                    @Override
                    public void onSessionFailed(@NonNull String reason) {
                        handlePipelineFailure(reason);
                    }
                }
        );
    }

    private void startVideoInternal() {
        CameraDevice dev = cameraDevice;
        LensOption lens = currentLens;
        VideoQualityOption quality = currentVideoQuality;
        if (dev == null || lens == null || quality == null || surfaceTexture == null || cameraThread == null) {
            return;
        }
        if (thermalGuard.getCurrentLevel() == ThermalLevel.CRITICAL) {
            notifyError("Device thermal CRITICAL: recording blocked");
            return;
        }

        CameraInfoModel info = capabilityRepository.getCameraInfo(lens.getCameraId());
        int orientationHint = computeJpegOrientation(info, deviceRotationDegrees);
        boolean withAudio = PermissionHelper.hasAudioPermission(appContext);

        Surface recSurface = videoEngine.prepareRecording(quality, orientationHint, withAudio);
        if (recSurface == null) {
            notifyError("Failed to prepare video recorder");
            return;
        }
        this.recorderSurface = recSurface;

        Size previewSize = capabilityRepository.choosePreviewSize4x3(lens.getCameraId(), 1440, 1080);
        surfaceTexture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
        if (previewSurface != null) {
            previewSurface.release();
        }
        previewSurface = new Surface(surfaceTexture);

        String sig = "VIDEO:" + previewSize.getWidth() + "x" + previewSize.getHeight()
                + ":" + quality.getWidth() + "x" + quality.getHeight() + "@" + quality.getFps();
        SessionManager.SessionKey key = new SessionManager.SessionKey(lens.getCameraId(), sig);

        sessionManager.ensureSession(
                dev,
                key,
                Arrays.asList(previewSurface, recSurface),
                cameraThread.getExecutor(),
                new SessionManager.SessionCallback() {
                    @Override
                    public void onSessionReady(@NonNull CameraCaptureSession session, boolean reused) {
                        startRepeatingPreview(dev, session, lens, true);
                        if (videoEngine.startRecording()) {
                            notifyRecordingState(true);
                        } else {
                            recorderSurface = null;
                            notifyError("Failed to start MediaRecorder");
                            configurePhotoSession(dev, lens);
                        }
                    }

                    @Override
                    public void onSessionFailed(@NonNull String reason) {
                        recorderSurface = null;
                        videoEngine.releaseRecorderOnly();
                        handlePipelineFailure(reason);
                    }
                }
        );
    }

    private void stopVideoInternal(boolean saveFile) {
        if (sessionManager.getActiveSession() != null) {
            try {
                sessionManager.getActiveSession().stopRepeating();
            } catch (Exception ignored) {
            }
        }
        recorderSurface = null;
        videoEngine.stopRecording(saveFile, new VideoEngine.RecordingCallback() {
            @Override
            public void onRecordingSaved(@NonNull Uri uri) {
                notifyMediaSaved(uri);
            }

            @Override
            public void onRecordingError(@NonNull String message) {
                notifyBanner(message);
            }
        });
        notifyRecordingState(false);

        if (started && cameraDevice != null && currentLens != null) {
            configurePhotoSession(cameraDevice, currentLens);
        }
    }

    private void startRepeatingPreview(
            @NonNull CameraDevice device,
            @NonNull CameraCaptureSession session,
            @NonNull LensOption lens,
            boolean recording
    ) {
        if (cameraThread == null) return;
        CameraInfoModel info = capabilityRepository.getCameraInfo(lens.getCameraId());
        try {
            int template = recording ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW;
            CaptureRequest.Builder builder = device.createCaptureRequest(template);
            addActivePreviewTargets(builder, recording);
            if (info != null) {
                applyCommonRequestParams(builder, info, lens, recording);
            }
            session.setRepeatingRequest(builder.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(
                        @NonNull CameraCaptureSession s,
                        @NonNull CaptureRequest request,
                        @NonNull TotalCaptureResult result
                ) {
                    dispatchExifSummary(lens, info, result);
                }
            }, cameraThread.getHandler());
        } catch (CameraAccessException | IllegalStateException e) {
            logger.e("CameraController", "setRepeatingRequest failed", e);
            handlePipelineFailure("Repeating preview failed: " + e.getMessage());
        }
    }

    private void addActivePreviewTargets(@NonNull CaptureRequest.Builder builder, boolean recording) {
        if (previewSurface != null && previewSurface.isValid()) {
            builder.addTarget(previewSurface);
        }
        if (recording && recorderSurface != null && recorderSurface.isValid()) {
            builder.addTarget(recorderSurface);
        }
    }

    private void applyCommonRequestParams(
            @NonNull CaptureRequest.Builder builder,
            @NonNull CameraInfoModel info,
            @NonNull LensOption lens,
            boolean recording
    ) {
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO);
        boolean videoAf = recording || currentMode == CaptureMode.VIDEO;
        builder.set(
                CaptureRequest.CONTROL_AF_MODE,
                videoAf
                        ? CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                        : CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        );
        builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);

        if (info.getZoomRatioRange() != null) {
            float clamped = Math.max(
                    info.getZoomRatioRange().getLower(),
                    Math.min(info.getZoomRatioRange().getUpper(), lens.getZoomRatio())
            );
            builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, clamped);
        }

        boolean safeMode = fallbackController.getCurrentState() == CameraFallbackState.SAFE_CAMERA2;
        if (recording && currentVideoQuality != null && currentVideoQuality.getFps() >= 60 && !safeMode) {
            Range<Integer> best60 = pickTargetFpsRange(info.getAeFpsRanges(), 60);
            if (best60 != null) {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, best60);
            }
        } else {
            Range<Integer> best30 = pickTargetFpsRange(info.getAeFpsRanges(), 30);
            if (best30 != null) {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, best30);
            }
        }

        boolean allowStab = !safeMode && thermalGuard.getCurrentLevel() == ThermalLevel.NORMAL;
        if (allowStab && recording && containsInt(info.getVideoStabilizationModes(),
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)) {
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON);
        }
    }

    @Nullable
    private static Range<Integer> pickTargetFpsRange(@NonNull List<Range<Integer>> ranges, int targetFps) {
        Range<Integer> exact = null;
        Range<Integer> bounded = null;
        for (Range<Integer> r : ranges) {
            if (r.getLower() == targetFps && r.getUpper() == targetFps) {
                exact = r;
                break;
            }
            if (r.getUpper() == targetFps) {
                bounded = r;
            }
        }
        return exact != null ? exact : bounded;
    }

    private void scheduleReopen(@NonNull String reason) {
        if (!started || cameraThread == null || currentLens == null) {
            return;
        }
        reopenAttempt++;
        if (reopenAttempt <= MAX_REOPEN_ATTEMPTS) {
            logger.w("CameraController", "Scheduling reopen #" + reopenAttempt
                    + " in " + REOPEN_DELAY_MS + "ms (" + reason + ")");
            notifyBanner("Reconnecting camera (" + reopenAttempt + "/" + MAX_REOPEN_ATTEMPTS + ")...");
            cameraThread.postDelayed(() -> {
                if (started && currentLens != null) {
                    openCameraInternal(currentLens);
                }
            }, REOPEN_DELAY_MS);
        } else {
            reopenAttempt = 0;
            handlePipelineFailure("Failed after " + MAX_REOPEN_ATTEMPTS + " reopen attempts: " + reason);
        }
    }

    private void handlePipelineFailure(@NonNull String reason) {
        boolean tierChanged = fallbackController.recordFailure(reason);
        CameraFallbackState state = fallbackController.getCurrentState();
        mainHandler.post(() -> {
            if (listener != null) {
                listener.onFallbackStateChanged(state);
            }
        });

        if (!started) return;

        if (state == CameraFallbackState.CAMERAX_EMERGENCY) {
            closeCameraInternal();
            notifyBanner("Switched to emergency CameraX fallback");
            mainHandler.post(this::startCameraXEmergency);
        } else if (tierChanged && currentLens != null && cameraThread != null) {
            notifyBanner("Switched to Safe Camera2 mode");
            closeCameraInternal();
            openCameraInternal(currentLens);
        } else {
            notifyError("Camera unavailable: " + reason);
        }
    }

    private void startCameraXEmergency() {
        if (emergencyLifecycleOwner == null || emergencyPreviewView == null || currentLens == null) {
            notifyError("Emergency CameraX targets not attached");
            return;
        }
        cameraXEmergencyEngine.start(
                emergencyLifecycleOwner,
                emergencyPreviewView,
                currentLens.isFront(),
                new CameraXEmergencyEngine.Callback() {
                    @Override
                    public void onReady() {
                        if (listener != null) {
                            listener.onFallbackStateChanged(CameraFallbackState.CAMERAX_EMERGENCY);
                        }
                    }

                    @Override public void onPhotoSaved(@NonNull Uri uri) { notifyMediaSaved(uri); }
                    @Override public void onVideoSaved(@NonNull Uri uri) { notifyMediaSaved(uri); }
                    @Override public void onError(@NonNull String message) { notifyError(message); }
                }
        );
    }

    private void handleThermalChanged(@NonNull ThermalLevel level) {
        mainHandler.post(() -> {
            if (listener != null) listener.onThermalLevelChanged(level);
        });
        if (level == ThermalLevel.MODERATE) {
            notifyBanner("Thermal MODERATE: disabling stabilization/effects");
        } else if (level == ThermalLevel.SEVERE) {
            if (currentVideoQuality != null && currentVideoQuality.getFps() > 30 && currentLens != null) {
                VideoQualityOption q30 = pick30FpsFallback(currentLens);
                currentVideoQuality = q30;
                notifyVideoQualityChanged(q30);
                notifyBanner("Thermal SEVERE: video capped at 30 fps");
            }
        } else if (level == ThermalLevel.CRITICAL) {
            notifyBanner("Thermal CRITICAL: stopping recording safely");
            if (cameraThread != null) {
                cameraThread.post(() -> {
                    if (videoEngine.isRecording()) {
                        stopVideoInternal(true);
                    }
                });
            }
        }
    }

    @NonNull
    private VideoQualityOption selectInitialVideoQuality(
            @NonNull LensOption lens,
            @Nullable VideoQualityOption requested
    ) {
        List<VideoQualityOption> options = capabilityRepository.getVideoQualityOptions(lens);
        if (requested != null) {
            for (VideoQualityOption opt : options) {
                if (opt.getWidth() == requested.getWidth() && opt.getFps() == requested.getFps()) {
                    return opt;
                }
            }
        }
        // Tahap 1 default: 4K 30 fps first if available, else highest validated option (<= 4K60)
        for (VideoQualityOption opt : options) {
            if (opt.getWidth() == 3840 && opt.getFps() == 30) {
                return opt;
            }
        }
        return options.get(0);
    }

    @NonNull
    private VideoQualityOption pick30FpsFallback(@NonNull LensOption lens) {
        List<VideoQualityOption> options = capabilityRepository.getVideoQualityOptions(lens);
        for (VideoQualityOption opt : options) {
            if (opt.getFps() <= 30) {
                return opt;
            }
        }
        return options.get(options.size() - 1);
    }

    private void dispatchExifSummary(
            @NonNull LensOption lens,
            @Nullable CameraInfoModel info,
            @NonNull TotalCaptureResult result
    ) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastExifDispatchMs < 250L) {
            return;
        }
        lastExifDispatchMs = now;

        Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
        Long expNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
        Float aperture = result.get(CaptureResult.LENS_APERTURE);
        if (aperture == null && info != null && info.getPrimaryAperture() > 0f) {
            aperture = info.getPrimaryAperture();
        }

        String shutterStr = "1/---";
        if (expNs != null && expNs > 0L) {
            double sec = expNs / 1_000_000_000.0;
            if (sec >= 0.5) {
                shutterStr = String.format(Locale.US, "%.1fs", sec);
            } else {
                shutterStr = "1/" + Math.max(1, Math.round(1.0 / sec));
            }
        }

        String summary = String.format(
                Locale.US,
                "%s  f/%.1f  ISO %s  %s",
                lens.getEquivMmLabel(),
                aperture != null ? aperture : 1.8f,
                iso != null ? String.valueOf(iso) : "---",
                shutterStr
        );
        mainHandler.post(() -> {
            if (listener != null) listener.onExifUpdate(summary);
        });
    }

    private static int computeJpegOrientation(@Nullable CameraInfoModel info, int deviceRotationDegrees) {
        if (info == null) return 90;
        int sensorOrientation = info.getSensorOrientation();
        if (info.getLensFacing() == CameraCharacteristics.LENS_FACING_FRONT) {
            return (sensorOrientation + deviceRotationDegrees) % 360;
        }
        return (sensorOrientation - deviceRotationDegrees + 360) % 360;
    }

    private static boolean containsInt(@NonNull int[] arr, int value) {
        for (int v : arr) {
            if (v == value) return true;
        }
        return false;
    }

    private static void closeDeviceSafely(@Nullable CameraDevice device) {
        if (device != null) {
            try {
                device.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void notifyBanner(@NonNull String msg) {
        mainHandler.post(() -> {
            if (listener != null) listener.onStatusBanner(msg);
        });
    }

    private void notifyError(@NonNull String msg) {
        mainHandler.post(() -> {
            if (listener != null) listener.onError(msg);
        });
    }

    private void notifyMediaSaved(@NonNull Uri uri) {
        mainHandler.post(() -> {
            if (listener != null) listener.onMediaSaved(uri);
        });
    }

    private void notifyRecordingState(boolean recording) {
        mainHandler.post(() -> {
            if (listener != null) listener.onRecordingStateChanged(recording);
        });
    }

    private void notifyVideoQualityChanged(@NonNull VideoQualityOption q) {
        mainHandler.post(() -> {
            if (listener != null) listener.onVideoQualityChanged(q);
        });
    }
}
