package com.syaepuddin.leicam.camera;

import android.graphics.ImageFormat;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CaptureFailure;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.TotalCaptureResult;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.util.Size;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.syaepuddin.leicam.storage.ExifWriter;
import com.syaepuddin.leicam.storage.MediaStoreSaver;
import com.syaepuddin.leicam.util.RangefinderLogger;

import java.nio.ByteBuffer;
import java.util.Objects;

public final class CaptureEngine {
    public interface CaptureListener {
        void onCaptureSaved(@NonNull android.net.Uri uri);
        void onCaptureFailed(@NonNull String message);
    }

    private static final int MAX_IMAGES = 4;

    private final MediaStoreSaver saver;
    private final RangefinderLogger logger;

    @Nullable private ImageReader imageReader;
    @Nullable private Size currentSize;
    @Nullable private PendingMetadata pendingMetadata;

    private static final class PendingMetadata {
        final int jpegOrientation;
        @Nullable CaptureListener listener;
        @Nullable TotalCaptureResult result;

        PendingMetadata(int jpegOrientation, @Nullable CaptureListener listener) {
            this.jpegOrientation = jpegOrientation;
            this.listener = listener;
        }
    }

    public CaptureEngine(@NonNull MediaStoreSaver saver, @NonNull RangefinderLogger logger) {
        this.saver = saver;
        this.logger = logger;
    }

    @NonNull
    public Surface prepare(@NonNull Size jpegSize, @NonNull Handler cameraHandler) {
        if (imageReader != null && Objects.equals(currentSize, jpegSize)) {
            return imageReader.getSurface();
        }
        close();
        ImageReader reader = ImageReader.newInstance(
                jpegSize.getWidth(),
                jpegSize.getHeight(),
                ImageFormat.JPEG,
                MAX_IMAGES
        );
        reader.setOnImageAvailableListener(this::onImageAvailable, cameraHandler);
        this.imageReader = reader;
        this.currentSize = jpegSize;
        logger.i("CaptureEngine", "Prepared JPEG ImageReader " + jpegSize.getWidth() + "x" + jpegSize.getHeight());
        return reader.getSurface();
    }

    public void captureStill(
            @NonNull CameraDevice device,
            @NonNull CameraCaptureSession session,
            @NonNull Handler cameraHandler,
            int jpegOrientation,
            float zoomRatio,
            boolean supportZoomRatio,
            @Nullable CaptureListener listener
    ) {
        if (imageReader == null) {
            if (listener != null) listener.onCaptureFailed("ImageReader not prepared");
            return;
        }
        try {
            CaptureRequest.Builder builder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            builder.addTarget(imageReader.getSurface());
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            builder.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation);
            builder.set(CaptureRequest.JPEG_QUALITY, (byte) 95);
            if (supportZoomRatio) {
                builder.set(CaptureRequest.CONTROL_ZOOM_RATIO, zoomRatio);
            }

            PendingMetadata meta = new PendingMetadata(jpegOrientation, listener);
            this.pendingMetadata = meta;

            session.capture(builder.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(
                        @NonNull CameraCaptureSession s,
                        @NonNull CaptureRequest request,
                        @NonNull TotalCaptureResult result
                ) {
                    meta.result = result;
                }

                @Override
                public void onCaptureFailed(
                        @NonNull CameraCaptureSession s,
                        @NonNull CaptureRequest request,
                        @NonNull CaptureFailure failure
                ) {
                    logger.e("CaptureEngine", "Still capture failed reason=" + failure.getReason(), null);
                    if (listener != null) {
                        listener.onCaptureFailed("Capture failure reason=" + failure.getReason());
                    }
                }
            }, cameraHandler);
        } catch (CameraAccessException | IllegalStateException e) {
            logger.e("CaptureEngine", "Failed to submit still capture", e);
            if (listener != null) {
                listener.onCaptureFailed("Still capture exception: " + e.getMessage());
            }
        }
    }

    private void onImageAvailable(@NonNull ImageReader reader) {
        byte[] bytes = null;
        try (Image image = reader.acquireNextImage()) {
            if (image != null) {
                ByteBuffer buffer = image.getPlanes()[0].getBuffer();
                bytes = new byte[buffer.remaining()];
                buffer.get(bytes);
            }
        } catch (Exception e) {
            logger.e("CaptureEngine", "Error reading JPEG image", e);
        }

        if (bytes == null || bytes.length == 0) {
            PendingMetadata meta = pendingMetadata;
            if (meta != null && meta.listener != null) {
                meta.listener.onCaptureFailed("Empty JPEG buffer");
            }
            return;
        }

        PendingMetadata meta = pendingMetadata;
        int orientation = meta != null ? meta.jpegOrientation : 0;
        ExifWriter.Metadata exifMeta = ExifWriter.Metadata.fromCaptureResult(
                meta != null ? meta.result : null,
                orientation
        );
        CaptureListener listener = meta != null ? meta.listener : null;

        saver.saveJpeg(bytes, exifMeta, new MediaStoreSaver.SaveCallback() {
            @Override
            public void onSaved(@NonNull android.net.Uri uri) {
                if (listener != null) listener.onCaptureSaved(uri);
            }

            @Override
            public void onError(@NonNull String message) {
                if (listener != null) listener.onCaptureFailed(message);
            }
        });
    }

    public void close() {
        ImageReader reader = imageReader;
        imageReader = null;
        currentSize = null;
        pendingMetadata = null;
        if (reader != null) {
            try {
                reader.close();
            } catch (Exception ignored) {
            }
        }
    }
}
