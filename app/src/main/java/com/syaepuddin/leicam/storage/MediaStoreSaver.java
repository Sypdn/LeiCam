package com.syaepuddin.leicam.storage;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Size;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.syaepuddin.leicam.util.RangefinderLogger;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class MediaStoreSaver {
    public interface SaveCallback {
        void onSaved(@NonNull Uri uri);
        void onError(@NonNull String message);
    }

    public interface ThumbnailCallback {
        void onLoaded(@Nullable Bitmap bitmap, @Nullable Uri uri);
    }

    private static final int MAX_PENDING_SAVES = 8;
    private static final String ALBUM_PATH = Environment.DIRECTORY_DCIM + "/RangefinderCam";

    private final Context appContext;
    private final RangefinderLogger logger;
    private final ThreadPoolExecutor executor;

    public MediaStoreSaver(@NonNull Context context, @NonNull RangefinderLogger logger) {
        this.appContext = context.getApplicationContext();
        this.logger = logger;
        this.executor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(MAX_PENDING_SAVES),
                r -> {
                    Thread t = new Thread(r, "RangefinderSaveQueue");
                    t.setDaemon(true);
                    return t;
                }
        );
    }

    public void saveJpeg(
            @NonNull byte[] jpegBytes,
            @NonNull ExifWriter.Metadata exifMeta,
            @Nullable SaveCallback callback
    ) {
        try {
            executor.execute(() -> doSaveJpeg(jpegBytes, exifMeta, callback));
        } catch (RejectedExecutionException e) {
            logger.w("MediaStoreSaver", "Save queue full, dropping frame");
            if (callback != null) {
                callback.onError("Save queue full");
            }
        }
    }

    public void saveVideoFile(
            @NonNull File tempVideoFile,
            @Nullable SaveCallback callback
    ) {
        try {
            executor.execute(() -> doSaveVideo(tempVideoFile, callback));
        } catch (RejectedExecutionException e) {
            logger.w("MediaStoreSaver", "Save queue full while saving video");
            if (callback != null) {
                callback.onError("Save queue full");
            }
        }
    }

    public void loadLatestThumbnail(@NonNull ThumbnailCallback callback) {
        try {
            executor.execute(() -> {
                ContentResolver resolver = appContext.getContentResolver();
                String[] projection = {MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE};
                String selection = "(" + MediaStore.Files.FileColumns.MEDIA_TYPE + "=? OR "
                        + MediaStore.Files.FileColumns.MEDIA_TYPE + "=?) AND "
                        + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?";
                String[] args = {
                        String.valueOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE),
                        String.valueOf(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO),
                        "%RangefinderCam%"
                };
                Uri queryUri = MediaStore.Files.getContentUri("external");
                try (Cursor cursor = resolver.query(
                        queryUri,
                        projection,
                        selection,
                        args,
                        MediaStore.Files.FileColumns.DATE_ADDED + " DESC"
                )) {
                    if (cursor != null && cursor.moveToFirst()) {
                        long id = cursor.getLong(0);
                        int mediaType = cursor.getInt(1);
                        Uri baseUri = mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                                ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                                : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                        Uri itemUri = ContentUris.withAppendedId(baseUri, id);
                        Bitmap bmp = resolver.loadThumbnail(itemUri, new Size(192, 192), null);
                        callback.onLoaded(bmp, itemUri);
                        return;
                    }
                } catch (Exception e) {
                    logger.w("MediaStoreSaver", "Thumbnail load failed: " + e.getMessage());
                }
                callback.onLoaded(null, null);
            });
        } catch (RejectedExecutionException ignored) {
            callback.onLoaded(null, null);
        }
    }

    private void doSaveJpeg(
            @NonNull byte[] jpegBytes,
            @NonNull ExifWriter.Metadata exifMeta,
            @Nullable SaveCallback callback
    ) {
        String name = "RFC_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()) + ".jpg";
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, ALBUM_PATH);
        values.put(MediaStore.Images.Media.IS_PENDING, 1);

        ContentResolver resolver = appContext.getContentResolver();
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            logger.e("MediaStoreSaver", "MediaStore insert returned null for JPEG", null);
            if (callback != null) callback.onError("MediaStore insert failed");
            return;
        }

        try {
            try (OutputStream os = resolver.openOutputStream(uri)) {
                if (os == null) {
                    throw new IOException("openOutputStream returned null");
                }
                os.write(jpegBytes);
                os.flush();
            }

            try (ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "rw")) {
                if (pfd != null) {
                    ExifWriter.writeJpegExif(pfd.getFileDescriptor(), exifMeta);
                }
            } catch (Exception exifErr) {
                logger.w("MediaStoreSaver", "EXIF write warning: " + exifErr.getMessage());
            }

            ContentValues done = new ContentValues();
            done.put(MediaStore.Images.Media.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            logger.i("MediaStoreSaver", "Saved JPEG: " + name + " (" + jpegBytes.length + " B)");
            if (callback != null) callback.onSaved(uri);
        } catch (Exception e) {
            logger.e("MediaStoreSaver", "Failed saving JPEG", e);
            try {
                resolver.delete(uri, null, null);
            } catch (Exception ignored) {
            }
            if (callback != null) callback.onError("JPEG save failed: " + e.getMessage());
        }
    }

    private void doSaveVideo(@NonNull File tempVideoFile, @Nullable SaveCallback callback) {
        if (!tempVideoFile.exists() || tempVideoFile.length() <= 0) {
            logger.e("MediaStoreSaver", "Temp video file missing or empty", null);
            //noinspection ResultOfMethodCallIgnored
            tempVideoFile.delete();
            if (callback != null) callback.onError("Empty video recording");
            return;
        }

        String name = "RFC_" + new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date()) + ".mp4";
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, name);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH, ALBUM_PATH);
        values.put(MediaStore.Video.Media.IS_PENDING, 1);

        ContentResolver resolver = appContext.getContentResolver();
        Uri uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            logger.e("MediaStoreSaver", "MediaStore insert returned null for Video", null);
            if (callback != null) callback.onError("MediaStore video insert failed");
            return;
        }

        try (FileInputStream fis = new FileInputStream(tempVideoFile);
             ParcelFileDescriptor pfd = resolver.openFileDescriptor(uri, "w")) {
            if (pfd == null) {
                throw new IOException("openFileDescriptor returned null");
            }
            try (FileOutputStream fos = new FileOutputStream(pfd.getFileDescriptor())) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = fis.read(buffer)) != -1) {
                    fos.write(buffer, 0, read);
                }
                fos.flush();
            }

            ContentValues done = new ContentValues();
            done.put(MediaStore.Video.Media.IS_PENDING, 0);
            resolver.update(uri, done, null, null);
            logger.i("MediaStoreSaver", "Saved Video: " + name + " (" + tempVideoFile.length() + " B)");
            if (callback != null) callback.onSaved(uri);
        } catch (Exception e) {
            logger.e("MediaStoreSaver", "Failed saving Video", e);
            try {
                resolver.delete(uri, null, null);
            } catch (Exception ignored) {
            }
            if (callback != null) callback.onError("Video save failed: " + e.getMessage());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tempVideoFile.delete();
        }
    }

    public void shutdown() {
        executor.shutdown();
    }
}
