package com.syaepuddin.leicam.camera;

import android.content.Context;
import android.media.MediaRecorder;
import android.net.Uri;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.syaepuddin.leicam.model.VideoQualityOption;
import com.syaepuddin.leicam.storage.MediaStoreSaver;
import com.syaepuddin.leicam.storage.RecordingFileManager;
import com.syaepuddin.leicam.util.RangefinderLogger;

import java.io.File;
import java.io.IOException;

public final class VideoEngine {
    public interface RecordingCallback {
        void onRecordingSaved(@NonNull Uri uri);
        void onRecordingError(@NonNull String message);
    }

    private final Context appContext;
    private final RecordingFileManager fileManager;
    private final MediaStoreSaver saver;
    private final RangefinderLogger logger;

    @Nullable private MediaRecorder mediaRecorder;
    @Nullable private File currentTempFile;
    private boolean recordingActive = false;

    public VideoEngine(
            @NonNull Context context,
            @NonNull MediaStoreSaver saver,
            @NonNull RangefinderLogger logger
    ) {
        this.appContext = context.getApplicationContext();
        this.fileManager = new RecordingFileManager(appContext);
        this.saver = saver;
        this.logger = logger;
        this.fileManager.cleanupOrphanedSegments();
    }

    public boolean isRecording() {
        return recordingActive;
    }

    @Nullable
    public Surface prepareRecording(
            @NonNull VideoQualityOption quality,
            int orientationHint,
            boolean withAudio
    ) {
        releaseRecorderOnly();
        File tempFile = fileManager.createTempVideoFile();
        currentTempFile = tempFile;

        // Try HEVC first, then H264 fallback if HAL/device rejects HEVC
        if (tryPrepare(tempFile, quality, orientationHint, withAudio, MediaRecorder.VideoEncoder.HEVC)) {
            return mediaRecorder != null ? mediaRecorder.getSurface() : null;
        }
        logger.w("VideoEngine", "HEVC prepare failed, falling back to H264");
        releaseRecorderOnly();
        if (tryPrepare(tempFile, quality, orientationHint, withAudio, MediaRecorder.VideoEncoder.H264)) {
            return mediaRecorder != null ? mediaRecorder.getSurface() : null;
        }

        releaseRecorderOnly();
        //noinspection ResultOfMethodCallIgnored
        tempFile.delete();
        currentTempFile = null;
        return null;
    }

    private boolean tryPrepare(
            @NonNull File outputFile,
            @NonNull VideoQualityOption quality,
            int orientationHint,
            boolean withAudio,
            int videoEncoder
    ) {
        MediaRecorder mr = new MediaRecorder(appContext);
        try {
            if (withAudio) {
                mr.setAudioSource(MediaRecorder.AudioSource.MIC);
            }
            mr.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            mr.setOutputFile(outputFile.getAbsolutePath());
            mr.setVideoEncodingBitRate(quality.getBitrate());
            mr.setVideoFrameRate(quality.getFps());
            mr.setVideoSize(quality.getWidth(), quality.getHeight());
            mr.setVideoEncoder(videoEncoder);
            if (withAudio) {
                mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                mr.setAudioChannels(2);
                mr.setAudioSamplingRate(48000);
                mr.setAudioEncodingBitRate(192000);
            }
            mr.setOrientationHint(orientationHint);
            mr.prepare();
            this.mediaRecorder = mr;
            logger.i("VideoEngine", "Prepared MediaRecorder " + quality.getWidth() + "x"
                    + quality.getHeight() + "@" + quality.getFps() + " encoder=" + videoEncoder);
            return true;
        } catch (IOException | RuntimeException e) {
            logger.e("VideoEngine", "MediaRecorder prepare failed (encoder=" + videoEncoder + ")", e);
            try {
                mr.reset();
            } catch (Exception ignored) {
            } finally {
                try {
                    mr.release();
                } catch (Exception ignored) {
                }
            }
            return false;
        }
    }

    public boolean startRecording() {
        MediaRecorder mr = mediaRecorder;
        if (mr == null) {
            return false;
        }
        try {
            RecordingForegroundService.start(appContext);
            mr.start();
            recordingActive = true;
            logger.i("VideoEngine", "Recording started");
            return true;
        } catch (RuntimeException e) {
            logger.e("VideoEngine", "MediaRecorder.start failed", e);
            recordingActive = false;
            RecordingForegroundService.stop(appContext);
            releaseRecorderOnly();
            return false;
        }
    }

    public void stopRecording(boolean saveFile, @Nullable RecordingCallback callback) {
        MediaRecorder mr = mediaRecorder;
        File temp = currentTempFile;
        mediaRecorder = null;
        currentTempFile = null;
        boolean wasActive = recordingActive;
        recordingActive = false;

        boolean stopSucceeded = false;
        try {
            if (mr != null && wasActive) {
                mr.stop();
                stopSucceeded = true;
                logger.i("VideoEngine", "Recording stopped cleanly");
            }
        } catch (RuntimeException e) {
            logger.e("VideoEngine", "MediaRecorder.stop failed (short or corrupt segment)", e);
        } finally {
            if (mr != null) {
                try {
                    mr.reset();
                } catch (Exception ignored) {
                } finally {
                    try {
                        mr.release();
                    } catch (Exception ignored) {
                    }
                }
            }
            try {
                RecordingForegroundService.stop(appContext);
            } catch (Exception ignored) {
            }
        }

        if (temp == null) {
            return;
        }

        if (saveFile && stopSucceeded && temp.exists() && temp.length() > 0) {
            saver.saveVideoFile(temp, new MediaStoreSaver.SaveCallback() {
                @Override
                public void onSaved(@NonNull Uri uri) {
                    if (callback != null) callback.onRecordingSaved(uri);
                }

                @Override
                public void onError(@NonNull String message) {
                    if (callback != null) callback.onRecordingError(message);
                }
            });
        } else {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            if (callback != null && saveFile) {
                callback.onRecordingError("Recording too short or failed to finalize");
            }
        }
    }

    public void releaseRecorderOnly() {
        recordingActive = false;
        MediaRecorder mr = mediaRecorder;
        mediaRecorder = null;
        if (mr != null) {
            try {
                mr.reset();
            } catch (Exception ignored) {
            } finally {
                try {
                    mr.release();
                } catch (Exception ignored) {
                }
            }
        }
        try {
            RecordingForegroundService.stop(appContext);
        } catch (Exception ignored) {
        }
    }
}
