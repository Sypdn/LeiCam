package com.syaepuddin.leicam.ui;

import android.animation.ValueAnimator;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Size;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.syaepuddin.leicam.R;
import com.syaepuddin.leicam.camera.CameraController;
import com.syaepuddin.leicam.camera.CapabilityRepository;
import com.syaepuddin.leicam.databinding.ActivityMainBinding;
import com.syaepuddin.leicam.model.CameraFallbackState;
import com.syaepuddin.leicam.model.CaptureMode;
import com.syaepuddin.leicam.model.LensOption;
import com.syaepuddin.leicam.model.ThermalLevel;
import com.syaepuddin.leicam.model.VideoQualityOption;
import com.syaepuddin.leicam.storage.MediaStoreSaver;
import com.syaepuddin.leicam.util.PermissionHelper;
import com.syaepuddin.leicam.util.RangefinderLogger;

import java.util.List;
import java.util.Locale;

public final class MainActivity extends AppCompatActivity {
    private ActivityMainBinding binding;
    private RangefinderLogger logger;
    private CapabilityRepository capabilityRepository;
    private MediaStoreSaver mediaStoreSaver;
    private CameraController cameraController;

    private List<LensOption> lensOptions;
    @Nullable private LensOption selectedLens;
    @Nullable private LensOption lastBackLens;
    private CaptureMode currentMode = CaptureMode.PHOTO;
    private int videoQualityIndex = 0;
    private List<VideoQualityOption> currentVideoOptions;
    @Nullable private Uri latestMediaUri;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private long recordingStartElapsedMs = 0L;
    private final Runnable timerTick = new Runnable() {
        @Override
        public void run() {
            if (cameraController != null && cameraController.isRecording()) {
                long sec = Math.max(0L, (SystemClock.elapsedRealtime() - recordingStartElapsedMs) / 1000L);
                long m = sec / 60L;
                long s = sec % 60L;
                binding.tvRecTimer.setText(String.format(Locale.US, "%02d:%02d", m, s));
                uiHandler.postDelayed(this, 500L);
            }
        }
    };
    private final Runnable hideBannerTask = () -> binding.tvBannerMessage.setVisibility(View.GONE);

    private final ActivityResultLauncher<String[]> permissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                updatePermissionUi();
                if (PermissionHelper.hasCameraPermission(this)) {
                    startCameraIfReady();
                }
            });

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        binding = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.main, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        logger = new RangefinderLogger(this);
        capabilityRepository = new CapabilityRepository(this, logger);
        mediaStoreSaver = new MediaStoreSaver(this, logger);
        cameraController = new CameraController(this, logger, capabilityRepository, mediaStoreSaver);
        cameraController.attachEmergencyTargets(this, binding.viewfinder.getEmergencyPreviewView());

        setupListeners();
        loadLenses();
        refreshGalleryThumb();
        updatePermissionUi();

        String[] missing = PermissionHelper.getMissingPermissions(this);
        if (missing.length > 0) {
            permissionLauncher.launch(missing);
        }
    }

    private void setupListeners() {
        cameraController.setListener(new CameraController.Listener() {
            @Override
            public void onCameraOpened(@NonNull LensOption lens, @NonNull Size previewSize, int sensorOrientation, boolean front) {
                int rot = getDisplay() != null ? getDisplay().getRotation() : 0;
                cameraController.setDeviceRotationDegrees(rotationToDegrees(rot));
                binding.viewfinder.configureTransform(previewSize, sensorOrientation, rot, front);
                updateStatusMeta();
            }

            @Override
            public void onLensZoomUpdated(@NonNull LensOption lens) {
                updateStatusMeta();
            }

            @Override
            public void onCameraClosed() {}

            @Override
            public void onExifUpdate(@NonNull String exifSummary) {
                binding.tvExifSummary.setText(exifSummary);
            }

            @Override
            public void onStatusBanner(@Nullable String message) {
                showBanner(message);
            }

            @Override
            public void onFallbackStateChanged(@NonNull CameraFallbackState state) {
                binding.viewfinder.setEmergencyMode(state == CameraFallbackState.CAMERAX_EMERGENCY);
                updateStatusMeta();
            }

            @Override
            public void onThermalLevelChanged(@NonNull ThermalLevel level) {
                updateStatusMeta();
            }

            @Override
            public void onVideoQualityChanged(@NonNull VideoQualityOption quality) {
                updateVideoQualityButton(quality);
            }

            @Override
            public void onRecordingStateChanged(boolean recording) {
                updateShutterVisual(recording);
                binding.recBadge.setVisibility(recording ? View.VISIBLE : View.GONE);
                if (recording) {
                    recordingStartElapsedMs = SystemClock.elapsedRealtime();
                    binding.tvRecTimer.setText("00:00");
                    uiHandler.post(timerTick);
                } else {
                    uiHandler.removeCallbacks(timerTick);
                }
            }

            @Override
            public void onMediaSaved(@NonNull Uri uri) {
                latestMediaUri = uri;
                refreshGalleryThumb();
            }

            @Override
            public void onError(@NonNull String userMessage) {
                showBanner(userMessage);
            }
        });

        binding.viewfinder.setSurfaceListener(new ViewfinderView.SurfaceListener() {
            @Override
            public void onSurfaceReady(@NonNull android.graphics.SurfaceTexture texture) {
                startCameraIfReady();
            }

            @Override
            public void onSurfaceDestroyed() {
                cameraController.stop();
            }
        });

        binding.viewfinder.setTapFocusListener((normX, normY) ->
                cameraController.triggerTapToFocus(normX, normY)
        );

        binding.btnGrantPermissions.setOnClickListener(v -> {
            String[] missing = PermissionHelper.getMissingPermissions(this);
            if (missing.length > 0) {
                permissionLauncher.launch(missing);
            }
        });

        binding.btnCapsDump.setOnClickListener(v ->
                startActivity(new Intent(this, CapabilityDumpActivity.class))
        );

        // Hidden debug menu via long-press on the top EXIF/status bar
        binding.topBar.setOnLongClickListener(v -> {
            startActivity(new Intent(this, DebugTestActivity.class));
            return true;
        });

        binding.btnModePhoto.setOnClickListener(v -> setMode(CaptureMode.PHOTO));
        binding.btnModeVideo.setOnClickListener(v -> setMode(CaptureMode.VIDEO));

        binding.btnVideoQuality.setOnClickListener(v -> cycleVideoQuality());

        binding.btnShutter.setOnClickListener(v -> {
            if (!PermissionHelper.hasCameraPermission(this)) return;
            if (currentMode == CaptureMode.PHOTO) {
                pulseShutter();
                cameraController.capturePhoto(null);
            } else {
                cameraController.toggleVideoRecording();
            }
        });

        binding.btnFlipCamera.setOnClickListener(v -> toggleFrontBack());

        binding.ivGalleryThumb.setOnClickListener(v -> {
            if (latestMediaUri == null) {
                Toast.makeText(this, "No media saved yet", Toast.LENGTH_SHORT).show();
                return;
            }
            Intent viewIntent = new Intent(Intent.ACTION_VIEW, latestMediaUri);
            viewIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(viewIntent);
        });
    }

    private void loadLenses() {
        lensOptions = capabilityRepository.buildLensOptions();
        binding.lensRow.removeAllViews();

        if (lensOptions.isEmpty()) {
            showBanner("No cameras detected");
            return;
        }

        // Default to 1x back camera
        selectedLens = lensOptions.get(0);
        for (LensOption opt : lensOptions) {
            if ("1x".equals(opt.getId())) {
                selectedLens = opt;
                break;
            }
        }
        if (selectedLens != null && !selectedLens.isFront()) {
            lastBackLens = selectedLens;
        }

        float density = getResources().getDisplayMetrics().density;
        int minSizePx = Math.round(48f * density);
        int marginPx = Math.round(6f * density);

        for (LensOption opt : lensOptions) {
            if (opt.isFront()) continue; // Front toggled via SELFIE button
            TextView tv = new TextView(this);
            tv.setTag(opt.getId());
            tv.setText(opt.getLabel() + "\n" + opt.getEquivMmLabel());
            tv.setTypeface(Typeface.MONOSPACE);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
            tv.setGravity(Gravity.CENTER);
            tv.setMinWidth(minSizePx);
            tv.setMinHeight(minSizePx);
            tv.setPadding(Math.round(12f * density), 0, Math.round(12f * density), 0);
            tv.setContentDescription("Select lens " + opt.getLabel() + " " + opt.getEquivMmLabel());

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    minSizePx
            );
            lp.setMargins(marginPx, 0, marginPx, 0);
            tv.setLayoutParams(lp);
            tv.setOnClickListener(v -> selectLens(opt));
            binding.lensRow.addView(tv);
        }

        if (selectedLens != null) {
            updateLensSelectionUi();
            refreshVideoOptionsForLens(selectedLens);
        }
    }

    private void selectLens(@NonNull LensOption lens) {
        selectedLens = lens;
        if (!lens.isFront()) {
            lastBackLens = lens;
        }
        updateLensSelectionUi();
        refreshVideoOptionsForLens(lens);
        cameraController.switchLens(lens);
    }

    private void toggleFrontBack() {
        if (lensOptions == null || lensOptions.isEmpty()) return;
        if (selectedLens != null && selectedLens.isFront()) {
            LensOption back = lastBackLens;
            if (back == null) {
                for (LensOption l : lensOptions) {
                    if (!l.isFront()) {
                        back = l;
                        break;
                    }
                }
            }
            if (back != null) selectLens(back);
        } else {
            for (LensOption l : lensOptions) {
                if (l.isFront()) {
                    selectLens(l);
                    return;
                }
            }
            showBanner("Front camera unavailable");
        }
    }

    private void updateLensSelectionUi() {
        for (int i = 0; i < binding.lensRow.getChildCount(); i++) {
            View child = binding.lensRow.getChildAt(i);
            if (child instanceof TextView tv) {
                boolean active = selectedLens != null && selectedLens.getId().equals(tv.getTag());
                tv.setBackgroundResource(active ? R.drawable.bg_button_accent : R.drawable.bg_button_border);
                tv.setTextColor(ContextCompat.getColor(
                        this,
                        active ? R.color.rf_accent : R.color.rf_text_primary
                ));
            }
        }
        boolean isFront = selectedLens != null && selectedLens.isFront();
        binding.btnFlipCamera.setText(isFront ? "REAR" : "SELFIE");
        binding.btnFlipCamera.setBackgroundResource(
                isFront ? R.drawable.bg_button_accent : R.drawable.bg_button_border
        );
    }

    private void refreshVideoOptionsForLens(@NonNull LensOption lens) {
        currentVideoOptions = capabilityRepository.getVideoQualityOptions(lens);
        videoQualityIndex = 0;
        for (int i = 0; i < currentVideoOptions.size(); i++) {
            VideoQualityOption opt = currentVideoOptions.get(i);
            if (opt.getWidth() == 3840 && opt.getFps() == 30) {
                videoQualityIndex = i;
                break;
            }
        }
        VideoQualityOption chosen = currentVideoOptions.get(videoQualityIndex);
        updateVideoQualityButton(chosen);
        cameraController.setVideoQuality(chosen);
    }

    private void cycleVideoQuality() {
        if (cameraController.isRecording() || currentVideoOptions == null || currentVideoOptions.isEmpty()) {
            return;
        }
        videoQualityIndex = (videoQualityIndex + 1) % currentVideoOptions.size();
        VideoQualityOption chosen = currentVideoOptions.get(videoQualityIndex);
        updateVideoQualityButton(chosen);
        cameraController.setVideoQuality(chosen);
    }

    private void updateVideoQualityButton(@NonNull VideoQualityOption quality) {
        binding.btnVideoQuality.setText(quality.getLabel());
        binding.btnVideoQuality.setTextColor(ContextCompat.getColor(
                this,
                quality.isDowngradedFrom4k60() ? R.color.rf_accent : R.color.rf_text_primary
        ));
    }

    private void setMode(@NonNull CaptureMode mode) {
        if (cameraController.isRecording() || currentMode == mode) {
            return;
        }
        currentMode = mode;
        boolean video = mode == CaptureMode.VIDEO;

        binding.btnModePhoto.setTextColor(ContextCompat.getColor(
                this, video ? R.color.rf_text_secondary : R.color.rf_accent));
        binding.btnModeVideo.setTextColor(ContextCompat.getColor(
                this, video ? R.color.rf_accent : R.color.rf_text_secondary));
        binding.btnVideoQuality.setVisibility(video ? View.VISIBLE : View.GONE);
        updateShutterVisual(false);

        if (ValueAnimator.areAnimatorsEnabled()) {
            binding.shutterInner.setAlpha(0.5f);
            binding.shutterInner.animate().alpha(1f).setDuration(140L).start();
        }
        cameraController.setCaptureMode(mode);
    }

    private void updateShutterVisual(boolean recording) {
        if (recording) {
            binding.shutterInner.setBackgroundResource(R.drawable.ic_shutter_recording);
        } else if (currentMode == CaptureMode.VIDEO) {
            binding.shutterInner.setBackgroundResource(R.drawable.ic_shutter_video);
        } else {
            binding.shutterInner.setBackgroundResource(R.drawable.ic_shutter_photo);
        }
    }

    private void pulseShutter() {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        binding.shutterInner.animate()
                .scaleX(0.88f)
                .scaleY(0.88f)
                .setDuration(70L)
                .withEndAction(() -> binding.shutterInner.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(80L)
                        .start())
                .start();
    }

    private void updateStatusMeta() {
        String text = cameraController.getFallbackState().getShortLabel()
                + " · " + cameraController.getThermalLevel().getShortLabel();
        binding.tvStatusMeta.setText(text);
    }

    private void showBanner(@Nullable String message) {
        uiHandler.removeCallbacks(hideBannerTask);
        if (message == null || message.isEmpty()) {
            binding.tvBannerMessage.setVisibility(View.GONE);
            return;
        }
        binding.tvBannerMessage.setText(message);
        binding.tvBannerMessage.setVisibility(View.VISIBLE);
        uiHandler.postDelayed(hideBannerTask, 3200L);
    }

    private void refreshGalleryThumb() {
        mediaStoreSaver.loadLatestThumbnail((bitmap, uri) -> runOnUiThread(() -> {
            latestMediaUri = uri;
            if (bitmap != null) {
                binding.ivGalleryThumb.setImageBitmap(bitmap);
            } else {
                binding.ivGalleryThumb.setImageDrawable(null);
            }
        }));
    }

    private void updatePermissionUi() {
        boolean hasCam = PermissionHelper.hasCameraPermission(this);
        binding.permissionOverlay.setVisibility(hasCam ? View.GONE : View.VISIBLE);
    }

    private void startCameraIfReady() {
        if (!PermissionHelper.hasCameraPermission(this) || selectedLens == null) {
            return;
        }
        android.graphics.SurfaceTexture tex = binding.viewfinder.getSurfaceTextureIfAvailable();
        if (tex == null) {
            return;
        }
        VideoQualityOption q = (currentVideoOptions != null && !currentVideoOptions.isEmpty())
                ? currentVideoOptions.get(videoQualityIndex)
                : null;
        cameraController.start(tex, selectedLens, currentMode, q);
    }

    private static int rotationToDegrees(int surfaceRotation) {
        switch (surfaceRotation) {
            case android.view.Surface.ROTATION_90: return 90;
            case android.view.Surface.ROTATION_180: return 180;
            case android.view.Surface.ROTATION_270: return 270;
            default: return 0;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatePermissionUi();
        startCameraIfReady();
        refreshGalleryThumb();
    }

    @Override
    protected void onPause() {
        super.onPause();
        uiHandler.removeCallbacks(timerTick);
        uiHandler.removeCallbacks(hideBannerTask);
        cameraController.stop();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mediaStoreSaver.shutdown();
    }
}
