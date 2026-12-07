package com.syaepuddin.leicam.storage;

import android.hardware.camera2.CaptureResult;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.exifinterface.media.ExifInterface;

import java.io.FileDescriptor;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class ExifWriter {
    public static final class Metadata {
        public final int jpegOrientation;
        @Nullable public final Integer iso;
        @Nullable public final Long exposureTimeNs;
        @Nullable public final Float focalLengthMm;
        @Nullable public final Float aperture;

        public Metadata(
                int jpegOrientation,
                @Nullable Integer iso,
                @Nullable Long exposureTimeNs,
                @Nullable Float focalLengthMm,
                @Nullable Float aperture
        ) {
            this.jpegOrientation = jpegOrientation;
            this.iso = iso;
            this.exposureTimeNs = exposureTimeNs;
            this.focalLengthMm = focalLengthMm;
            this.aperture = aperture;
        }

        @NonNull
        public static Metadata fromCaptureResult(@Nullable CaptureResult result, int jpegOrientation) {
            if (result == null) {
                return new Metadata(jpegOrientation, null, null, null, null);
            }
            return new Metadata(
                    jpegOrientation,
                    result.get(CaptureResult.SENSOR_SENSITIVITY),
                    result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                    result.get(CaptureResult.LENS_FOCAL_LENGTH),
                    result.get(CaptureResult.LENS_APERTURE)
            );
        }
    }

    private ExifWriter() {}

    public static void writeJpegExif(@NonNull FileDescriptor fd, @NonNull Metadata meta) throws IOException {
        ExifInterface exif = new ExifInterface(fd);
        String now = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(new Date());
        exif.setAttribute(ExifInterface.TAG_SOFTWARE, "Rangefinder Cam");
        exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL);
        exif.setAttribute(ExifInterface.TAG_DATETIME, now);
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, now);
        exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, now);

        if (meta.iso != null && meta.iso > 0) {
            exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, String.valueOf(meta.iso));
        }
        if (meta.exposureTimeNs != null && meta.exposureTimeNs > 0L) {
            double seconds = meta.exposureTimeNs / 1_000_000_000.0;
            exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, String.format(Locale.US, "%.8f", seconds));
        }
        if (meta.focalLengthMm != null && meta.focalLengthMm > 0f) {
            int num = Math.round(meta.focalLengthMm * 100f);
            exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, num + "/100");
        }
        if (meta.aperture != null && meta.aperture > 0f) {
            int num = Math.round(meta.aperture * 100f);
            exif.setAttribute(ExifInterface.TAG_F_NUMBER, num + "/100");
        }
        if (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
                == ExifInterface.ORIENTATION_UNDEFINED) {
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(degreesToExifOrientation(meta.jpegOrientation)));
        }
        exif.saveAttributes();
    }

    private static int degreesToExifOrientation(int degrees) {
        int normalized = ((degrees % 360) + 360) % 360;
        switch (normalized) {
            case 90:
                return ExifInterface.ORIENTATION_ROTATE_90;
            case 180:
                return ExifInterface.ORIENTATION_ROTATE_180;
            case 270:
                return ExifInterface.ORIENTATION_ROTATE_270;
            default:
                return ExifInterface.ORIENTATION_NORMAL;
        }
    }
}
