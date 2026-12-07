package com.syaepuddin.leicam.camera;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.camera.core.AspectRatio;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageCapture;
import androidx.camera.core.ImageCaptureException;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.video.MediaStoreOutputOptions;
import androidx.camera.video.Quality;
import androidx.camera.video.QualitySelector;
import androidx.camera.video.Recorder;
import androidx.camera.video.Recording;
import androidx.camera.video.VideoCapture;
import androidx.camera.video.VideoRecordEvent;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.LifecycleOwner;

import com.google.common.util.concurrent.ListenableFuture;
import com.syaepuddin.leicam.util.RangefinderLogger;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class CameraXEmergencyEngine {
    public interface Callback {
        void onReady();
        void onPhotoSaved(@NonNull Uri uri);
        void onVideoSaved(@NonNull Uri uri);
        void onError(@NonNull String message);
    }

    private final Context appContext;
    private final RangefinderLogger logger;

    @Nullable private ProcessCameraProvider cameraProvider;
    @Nullable private ImageCapture imageCapture;
    @Nullable private VideoCapture<Recorder> videoCapture;
    @Nullable private Recording activeRecording;

    public CameraXEmergencyEngine(@NonNull Context context, @NonNull RangefinderLogger logger) {
        this.appContext = context.getApplicationContext();
        this.logger = logger;
    }

    public void start(
            @NonNull LifecycleOwner lifecycleOwner,
            @NonNull PreviewView previewView,
            boolean front,
            @NonNull Callback callback
    ) {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(appContext);
        future.addListener(() -> {
            try {
                cameraProvider = future.get();
                cameraProvider.unbindAll();

                CameraSelector selector = front
                        ? CameraSelector.DEFAULT_FRONT_CAMERA
                        : CameraSelector.DEFAULT_BACK_CAMERA;

                @SuppressWarnings("deprecation")
                Preview preview = new Preview.Builder()
                        .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                        .build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());

                @SuppressWarnings("deprecation")
                ImageCapture imgCap = new ImageCapture.Builder()
                        .setTargetAspectRatio(AspectRatio.RATIO_4_3)
                        .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                        .build();

                Recorder recorder = new Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(Quality.FHD))
                        .build();
                VideoCapture<Recorder> vidCap = VideoCapture.withOutput(recorder);

                cameraProvider.bindToLifecycle(lifecycleOwner, selector, preview, imgCap, vidCap);
                this.imageCapture = imgCap;
                this.videoCapture = vidCap;
                logger.w("CameraXEmergency", "CameraX emergency pipeline bound (front=" + front + ")");
                callback.onReady();
            } catch (Exception e) {
                logger.e("CameraXEmergency", "Failed to bind CameraX emergency pipeline", e);
                callback.onError("CameraX fallback failed: " + e.getMessage());
            }
        }, ContextCompat.getMainExecutor(appContext));
    }

    public void capturePhoto(@NonNull Callback callback) {
        ImageCapture imgCap = imageCapture;
        if (imgCap == null) {
            callback.onError("CameraX ImageCapture not ready");
            return;
        }
        String name = "RFC_EMRG_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".jpg";
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/RangefinderCam");

        ImageCapture.OutputFileOptions opts = new ImageCapture.OutputFileOptions.Builder(
                appContext.getContentResolver(),
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                values
        ).build();

        imgCap.takePicture(opts, ContextCompat.getMainExecutor(appContext), new ImageCapture.OnImageSavedCallback() {
            @Override
            public void onImageSaved(@NonNull ImageCapture.OutputFileResults results) {
                if (results.getSavedUri() != null) {
                    callback.onPhotoSaved(results.getSavedUri());
                }
            }

            @Override
            public void onError(@NonNull ImageCaptureException exception) {
                callback.onError("CameraX photo error: " + exception.getMessage());
            }
        });
    }

    public boolean isRecording() {
        return activeRecording != null;
    }

    @SuppressWarnings("MissingPermission")
    public void startVideo(boolean withAudio, @NonNull Callback callback) {
        VideoCapture<Recorder> vidCap = videoCapture;
        if (vidCap == null || activeRecording != null) {
            return;
        }
        String name = "RFC_EMRG_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".mp4";
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/RangefinderCam");

        MediaStoreOutputOptions out = new MediaStoreOutputOptions.Builder(
                appContext.getContentResolver(),
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build();

        RecordingForegroundService.start(appContext);
        var pending = vidCap.getOutput().prepareRecording(appContext, out);
        if (withAudio) {
            pending = pending.withAudioEnabled();
        }
        activeRecording = pending.start(ContextCompat.getMainExecutor(appContext), event -> {
            if (event instanceof VideoRecordEvent.Finalize finalizeEvent) {
                activeRecording = null;
                RecordingForegroundService.stop(appContext);
                if (finalizeEvent.hasError()) {
                    callback.onError("CameraX video error: " + finalizeEvent.getError());
                } else {
                    callback.onVideoSaved(finalizeEvent.getOutputResults().getOutputUri());
                }
            }
        });
    }

    public void stopVideo() {
        Recording rec = activeRecording;
        if (rec != null) {
            rec.stop();
        }
    }

    public void stop() {
        stopVideo();
        if (cameraProvider != null) {
            cameraProvider.unbindAll();
        }
        imageCapture = null;
        videoCapture = null;
    }
}
