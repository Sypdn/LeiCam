package com.syaepuddin.leicam.ui;

import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.net.Uri;
import android.os.Bundle;
import android.util.Size;
import android.view.View;
import android.view.WindowManager;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.syaepuddin.leicam.camera.CameraController;
import com.syaepuddin.leicam.camera.CapabilityRepository;
import com.syaepuddin.leicam.camera.CaptureEngine;
import com.syaepuddin.leicam.databinding.ActivityDebugTestBinding;
import com.syaepuddin.leicam.model.CameraFallbackState;
import com.syaepuddin.leicam.model.CaptureMode;
import com.syaepuddin.leicam.model.LensOption;
import com.syaepuddin.leicam.model.ThermalLevel;
import com.syaepuddin.leicam.model.VideoQualityOption;
import com.syaepuddin.leicam.storage.MediaStoreSaver;
import com.syaepuddin.leicam.util.PermissionHelper;
import com.syaepuddin.leicam.util.RangefinderLogger;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class DebugTestActivity extends AppCompatActivity {
    private static final int[] CYCLE_CHOICES = {5, 10, 25, 50};

    private ActivityDebugTestBinding binding;
    private RangefinderLogger logger;
    private CapabilityRepository capabilityRepository;
    private MediaStoreSaver mediaStoreSaver;
    private CameraController cameraController;
    private List<LensOption> lenses;

    private final ExecutorService soakExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean soakRunning = new AtomicBoolean(false);
    private final AtomicInteger passCount = new AtomicInteger(0);
    private final AtomicInteger failCount = new AtomicInteger(0);

    private int cycleChoiceIndex = 1; // 10 cycles default
    @Nullable private volatile CountDownLatch openLatch;
    @Nullable private volatile CountDownLatch zoomLatch;
    @Nullable private volatile CountDownLatch closeLatch;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowCompat.enableEdgeToEdge(getWindow());
        binding = ActivityDebugTestBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootDebug, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        logger = new RangefinderLogger(this);
        capabilityRepository = new CapabilityRepository(this, logger);
        mediaStoreSaver = new MediaStoreSaver(this, logger);
        cameraController = new CameraController(this, logger, capabilityRepository, mediaStoreSaver);
        cameraController.attachEmergencyTargets(this, binding.debugViewfinder.getEmergencyPreviewView());

        lenses = capabilityRepository.buildLensOptions();

        cameraController.setListener(new CameraController.Listener() {
            @Override
            public void onCameraOpened(@NonNull LensOption lens, @NonNull Size previewSize, int sensorOrientation, boolean front) {
                int rot = getDisplay() != null ? getDisplay().getRotation() : 0;
                binding.debugViewfinder.configureTransform(previewSize, sensorOrientation, rot, front);
                CountDownLatch latch = openLatch;
                if (latch != null) latch.countDown();
            }

            @Override
            public void onLensZoomUpdated(@NonNull LensOption lens) {
                CountDownLatch latch = zoomLatch;
                if (latch != null) latch.countDown();
            }

            @Override
            public void onCameraClosed() {
                CountDownLatch latch = closeLatch;
                if (latch != null) latch.countDown();
            }

            @Override public void onExifUpdate(@NonNull String exifSummary) {}
            @Override public void onStatusBanner(@Nullable String message) {}
            @Override public void onFallbackStateChanged(@NonNull CameraFallbackState state) {
                binding.debugViewfinder.setEmergencyMode(state == CameraFallbackState.CAMERAX_EMERGENCY);
            }
            @Override public void onThermalLevelChanged(@NonNull ThermalLevel level) {}
            @Override public void onVideoQualityChanged(@NonNull VideoQualityOption quality) {}
            @Override public void onRecordingStateChanged(boolean recording) {}
            @Override public void onMediaSaved(@NonNull Uri uri) {}
            @Override public void onError(@NonNull String userMessage) {
                logger.e("SoakTest", "Controller error: " + userMessage, null);
                failCount.incrementAndGet();
            }
        });

        binding.btnBack.setOnClickListener(v -> finish());
        binding.btnCycleCount.setOnClickListener(v -> {
            if (soakRunning.get()) return;
            cycleChoiceIndex = (cycleChoiceIndex + 1) % CYCLE_CHOICES.length;
            binding.btnCycleCount.setText("CYCLES: " + CYCLE_CHOICES[cycleChoiceIndex]);
        });
        binding.btnRunSoak.setOnClickListener(v -> startSoak());
        binding.btnStopSoak.setOnClickListener(v -> {
            soakRunning.set(false);
            logger.w("SoakTest", "Soak stop requested by user");
        });
        binding.btnShareLog.setOnClickListener(v -> shareLog());

        refreshLogView("IDLE");
    }

    private void startSoak() {
        if (soakRunning.get()) return;
        if (!PermissionHelper.hasCameraPermission(this)) {
            Toast.makeText(this, "Grant CAMERA permission in MainActivity first", Toast.LENGTH_SHORT).show();
            return;
        }
        SurfaceTexture tex = binding.debugViewfinder.getSurfaceTextureIfAvailable();
        if (tex == null) {
            Toast.makeText(this, "Viewfinder surface not ready yet", Toast.LENGTH_SHORT).show();
            return;
        }
        if (lenses.isEmpty()) {
            Toast.makeText(this, "No cameras discovered", Toast.LENGTH_SHORT).show();
            return;
        }

        int cycles = CYCLE_CHOICES[cycleChoiceIndex];
        soakRunning.set(true);
        passCount.set(0);
        failCount.set(0);
        binding.btnRunSoak.setEnabled(false);

        soakExecutor.execute(() -> {
            logger.i("SoakTest", "=== SOAK SUITE START (" + cycles + " cycles) ===");
            LensOption primaryLens = lenses.get(0);
            for (LensOption l : lenses) {
                if ("1x".equals(l.getId())) {
                    primaryLens = l;
                    break;
                }
            }

            // 1. Open / close camera cycles
            for (int i = 1; i <= cycles && soakRunning.get(); i++) {
                openLatch = new CountDownLatch(1);
                closeLatch = new CountDownLatch(1);
                final LensOption target = primaryLens;
                runOnUiThread(() -> cameraController.start(tex, target, CaptureMode.PHOTO, null));

                boolean opened = awaitLatch(openLatch, 4000L);
                if (opened) {
                    passCount.incrementAndGet();
                    logger.i("SoakTest", "Open/Close cycle " + i + "/" + cycles + " OPEN OK");
                } else {
                    failCount.incrementAndGet();
                    logger.e("SoakTest", "Open/Close cycle " + i + "/" + cycles + " OPEN TIMEOUT", null);
                }

                sleepQuiet(250L);
                cameraController.stop();
                awaitLatch(closeLatch, 2500L);
                sleepQuiet(150L);
                final int idx = i;
                runOnUiThread(() -> refreshLogView("OPEN/CLOSE " + idx + "/" + cycles));
            }

            // 2. Rapid lens switches
            if (soakRunning.get() && lenses.size() > 1) {
                openLatch = new CountDownLatch(1);
                final LensOption startLens = primaryLens;
                runOnUiThread(() -> cameraController.start(tex, startLens, CaptureMode.PHOTO, null));
                awaitLatch(openLatch, 4000L);

                String activeCameraId = startLens.getCameraId();
                for (int i = 1; i <= cycles && soakRunning.get(); i++) {
                    LensOption next = lenses.get(i % lenses.size());
                    boolean sameCameraId = activeCameraId.equals(next.getCameraId());
                    openLatch = new CountDownLatch(1);
                    zoomLatch = new CountDownLatch(1);
                    cameraController.switchLens(next);

                    if (sameCameraId) {
                        if (awaitLatch(zoomLatch, 2000L)) {
                            passCount.incrementAndGet();
                            logger.i("SoakTest", "Lens switch " + i + " -> " + next.getId() + " (reused session OK)");
                        } else {
                            failCount.incrementAndGet();
                            logger.e("SoakTest", "Lens switch " + i + " -> " + next.getId() + " ZOOM TIMEOUT", null);
                        }
                    } else if (awaitLatch(openLatch, 4000L)) {
                        activeCameraId = next.getCameraId();
                        passCount.incrementAndGet();
                        logger.i("SoakTest", "Lens switch " + i + " -> " + next.getId() + " OK");
                    } else {
                        failCount.incrementAndGet();
                        logger.e("SoakTest", "Lens switch " + i + " -> " + next.getId() + " TIMEOUT", null);
                    }
                    sleepQuiet(300L);
                    final int idx = i;
                    runOnUiThread(() -> refreshLogView("LENS SWITCH " + idx + "/" + cycles));
                }
            }

            // 3. Burst capture test
            if (soakRunning.get()) {
                int burstCount = Math.min(cycles, 10);
                for (int i = 1; i <= burstCount && soakRunning.get(); i++) {
                    CountDownLatch capLatch = new CountDownLatch(1);
                    final int shotIdx = i;
                    cameraController.capturePhoto(new CaptureEngine.CaptureListener() {
                        @Override
                        public void onCaptureSaved(@NonNull Uri uri) {
                            passCount.incrementAndGet();
                            logger.i("SoakTest", "Burst shot " + shotIdx + " SAVED " + uri);
                            capLatch.countDown();
                        }

                        @Override
                        public void onCaptureFailed(@NonNull String message) {
                            failCount.incrementAndGet();
                            logger.e("SoakTest", "Burst shot " + shotIdx + " FAIL: " + message, null);
                            capLatch.countDown();
                        }
                    });
                    if (!awaitLatch(capLatch, 6000L)) {
                        failCount.incrementAndGet();
                        logger.e("SoakTest", "Burst shot " + shotIdx + " TIMEOUT", null);
                    }
                    sleepQuiet(250L);
                    runOnUiThread(() -> refreshLogView("BURST " + shotIdx + "/" + burstCount));
                }
            }

            cameraController.stop();
            logger.i("SoakTest", String.format(Locale.US,
                    "=== SOAK SUITE DONE · PASS=%d FAIL=%d TIER=%s THERM=%s ===",
                    passCount.get(), failCount.get(),
                    cameraController.getFallbackState().name(),
                    cameraController.getThermalLevel().name()));
            soakRunning.set(false);
            runOnUiThread(() -> {
                binding.btnRunSoak.setEnabled(true);
                refreshLogView("DONE");
            });
        });
    }

    private void refreshLogView(@NonNull String stage) {
        binding.tvSoakSummary.setText(String.format(
                Locale.US,
                "%s · PASS %d · FAIL %d",
                stage,
                passCount.get(),
                failCount.get()
        ));
        binding.tvSoakLog.setText(logger.readRecentLines(80));
        binding.scrollLog.post(() -> binding.scrollLog.fullScroll(View.FOCUS_DOWN));
    }

    private void shareLog() {
        File logFile = logger.getLogFile();
        if (!logFile.exists()) {
            Toast.makeText(this, "Log file is empty", Toast.LENGTH_SHORT).show();
            return;
        }
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", logFile);
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_STREAM, uri);
        intent.putExtra(Intent.EXTRA_SUBJECT, "rangefinder_cam.log");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(intent, "Share rangefinder_cam.log"));
    }

    private static boolean awaitLatch(@Nullable CountDownLatch latch, long timeoutMs) {
        if (latch == null) return false;
        try {
            return latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        soakRunning.set(false);
        cameraController.stop();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        soakRunning.set(false);
        soakExecutor.shutdownNow();
        mediaStoreSaver.shutdown();
    }
}
