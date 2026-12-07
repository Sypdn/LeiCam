package com.syaepuddin.leicam.storage;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.MediaRecorder;
import android.os.SystemClock;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.syaepuddin.leicam.model.VideoCodec;
import com.syaepuddin.leicam.model.VideoQualityOption;
import com.syaepuddin.leicam.util.RangefinderLogger;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class SegmentRecorder {
    public static final class Stats {
        public final long videoFramesEncoded;
        public final long audioFramesEncoded;
        public final int segmentCount;
        public final long totalBytesWritten;

        Stats(long videoFramesEncoded, long audioFramesEncoded, int segmentCount, long totalBytesWritten) {
            this.videoFramesEncoded = videoFramesEncoded;
            this.audioFramesEncoded = audioFramesEncoded;
            this.segmentCount = segmentCount;
            this.totalBytesWritten = totalBytesWritten;
        }
    }

    private static final long SEGMENT_ROTATION_US = 300_000_000L; // 5 minutes per crash-safe segment
    private static final int AUDIO_SAMPLE_RATE = 48000;
    private static final int AUDIO_BITRATE = 192000;
    private static final int AUDIO_CHANNEL_COUNT = 2;
    private static final int MAX_PRE_MUXER_QUEUE = 90;

    private static final class PendingSample {
        final boolean isVideo;
        final ByteBuffer data;
        final MediaCodec.BufferInfo info;

        PendingSample(boolean isVideo, @NonNull ByteBuffer src, @NonNull MediaCodec.BufferInfo srcInfo) {
            this.isVideo = isVideo;
            this.data = ByteBuffer.allocateDirect(srcInfo.size);
            ByteBuffer dup = src.duplicate();
            dup.position(srcInfo.offset);
            dup.limit(srcInfo.offset + srcInfo.size);
            this.data.put(dup);
            this.data.flip();

            this.info = new MediaCodec.BufferInfo();
            this.info.set(0, srcInfo.size, srcInfo.presentationTimeUs, srcInfo.flags);
        }
    }

    private final RecordingFileManager fileManager;
    private final RangefinderLogger logger;
    private final Object muxerLock = new Object();

    @Nullable private MediaCodec videoEncoder;
    @Nullable private Surface inputSurface;
    @Nullable private MediaCodec audioEncoder;
    @Nullable private AudioRecord audioRecord;

    @Nullable private MediaMuxer currentMuxer;
    @Nullable private MediaFormat videoOutputFormat;
    @Nullable private MediaFormat audioOutputFormat;
    private int videoTrackIndex = -1;
    private int audioTrackIndex = -1;
    private boolean muxerStarted = false;

    private final ArrayDeque<PendingSample> preStartQueue = new ArrayDeque<>();
    private final List<File> completedSegments = new ArrayList<>();
    @Nullable private File currentSegmentFile;
    private String sessionTag = "";
    private int segmentIndex = 0;
    private int orientationHint = 0;
    private boolean withAudio = false;
    private boolean realtimeTimestampSource = false;

    private volatile boolean running = false;
    private volatile boolean stopRequested = false;

    private long firstSegmentVideoPtsUs = -1L;
    private long lastVideoPtsUs = 0L;
    private long lastAudioPtsUs = 0L;
    private long videoFrameCount = 0L;
    private long audioFrameCount = 0L;

    @Nullable private Thread videoDrainThread;
    @Nullable private Thread audioCaptureThread;
    @Nullable private Thread audioDrainThread;
    @Nullable private CountDownLatch videoEosLatch;
    @Nullable private CountDownLatch audioEosLatch;

    public SegmentRecorder(@NonNull RecordingFileManager fileManager, @NonNull RangefinderLogger logger) {
        this.fileManager = fileManager;
        this.logger = logger;
    }

    @SuppressLint("MissingPermission")
    @Nullable
    public Surface prepare(
            @NonNull VideoQualityOption quality,
            @NonNull VideoCodec codec,
            int orientationHint,
            boolean withAudio,
            boolean realtimeTimestampSource
    ) {
        releaseInternal();
        this.orientationHint = orientationHint;
        this.withAudio = withAudio;
        this.realtimeTimestampSource = realtimeTimestampSource;
        this.sessionTag = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        this.segmentIndex = 0;
        this.completedSegments.clear();
        this.preStartQueue.clear();
        this.videoOutputFormat = null;
        this.audioOutputFormat = null;
        this.videoTrackIndex = -1;
        this.audioTrackIndex = -1;
        this.muxerStarted = false;
        this.firstSegmentVideoPtsUs = -1L;
        this.lastVideoPtsUs = 0L;
        this.lastAudioPtsUs = 0L;
        this.videoFrameCount = 0L;
        this.audioFrameCount = 0L;

        MediaCodec vCodec = null;
        MediaCodec aCodec = null;
        AudioRecord aRec = null;
        try {
            MediaFormat vFmt = MediaFormat.createVideoFormat(
                    codec.getMimeType(),
                    quality.getWidth(),
                    quality.getHeight()
            );
            vFmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            vFmt.setInteger(MediaFormat.KEY_BIT_RATE, quality.getBitrate());
            vFmt.setInteger(MediaFormat.KEY_FRAME_RATE, quality.getFps());
            vFmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);

            vCodec = MediaCodec.createEncoderByType(codec.getMimeType());
            vCodec.configure(vFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            Surface surface = vCodec.createInputSurface();

            if (withAudio) {
                MediaFormat aFmt = MediaFormat.createAudioFormat(
                        MediaFormat.MIMETYPE_AUDIO_AAC,
                        AUDIO_SAMPLE_RATE,
                        AUDIO_CHANNEL_COUNT
                );
                aFmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
                aFmt.setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE);
                aFmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384);

                aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
                aCodec.configure(aFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);

                int minBuf = AudioRecord.getMinBufferSize(
                        AUDIO_SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT
                );
                int bufSize = Math.max(minBuf * 4, 16384);
                aRec = new AudioRecord(
                        MediaRecorder.AudioSource.CAMCORDER,
                        AUDIO_SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        bufSize
                );
                if (aRec.getState() != AudioRecord.STATE_INITIALIZED) {
                    throw new IOException("AudioRecord initialization failed");
                }
            }

            openNextMuxerSegment();

            this.videoEncoder = vCodec;
            this.inputSurface = surface;
            this.audioEncoder = aCodec;
            this.audioRecord = aRec;

            logger.i("SegmentRecorder", "Prepared " + codec.getLabel() + " "
                    + quality.getWidth() + "x" + quality.getHeight() + "@" + quality.getFps()
                    + " audio=" + withAudio);
            return surface;
        } catch (Exception e) {
            logger.e("SegmentRecorder", "Prepare failed for " + codec.getLabel(), e);
            safeReleaseCodec(vCodec);
            safeReleaseCodec(aCodec);
            safeReleaseAudioRecord(aRec);
            releaseInternal();
            return null;
        }
    }

    public boolean start() {
        if (videoEncoder == null || currentMuxer == null || running) {
            return false;
        }
        try {
            stopRequested = false;
            running = true;
            videoEosLatch = new CountDownLatch(1);
            audioEosLatch = new CountDownLatch(withAudio ? 1 : 0);

            videoEncoder.start();
            if (withAudio && audioEncoder != null && audioRecord != null) {
                audioEncoder.start();
                audioRecord.startRecording();
                audioCaptureThread = new Thread(this::runAudioCaptureLoop, "SegmentAudioCap");
                audioDrainThread = new Thread(this::runAudioDrainLoop, "SegmentAudioDrain");
                audioCaptureThread.start();
                audioDrainThread.start();
            }
            videoDrainThread = new Thread(this::runVideoDrainLoop, "SegmentVideoDrain");
            videoDrainThread.start();
            logger.i("SegmentRecorder", "Started segment recording (" + sessionTag + ")");
            return true;
        } catch (Exception e) {
            logger.e("SegmentRecorder", "Start failed", e);
            running = false;
            stopRequested = true;
            releaseInternal();
            return false;
        }
    }

    @Nullable
    public File stopAndFinalize(boolean saveFile) {
        if (!running && videoEncoder == null) {
            return null;
        }
        stopRequested = true;
        running = false;

        try {
            if (videoEncoder != null) {
                try {
                    videoEncoder.signalEndOfInputStream();
                } catch (Exception e) {
                    logger.w("SegmentRecorder", "signalEndOfInputStream warning: " + e.getMessage());
                }
            }
            awaitQuiet(videoEosLatch, 3000L);
            awaitQuiet(audioEosLatch, 2000L);
            joinQuiet(videoDrainThread, 1000L);
            joinQuiet(audioCaptureThread, 1000L);
            joinQuiet(audioDrainThread, 1000L);
        } finally {
            synchronized (muxerLock) {
                finalizeCurrentMuxerLocked(saveFile);
            }
            releaseCodecsAndAudioOnly();
        }

        if (!saveFile || completedSegments.isEmpty()) {
            deleteAllSegments();
            return null;
        }

        try {
            if (completedSegments.size() == 1) {
                File single = completedSegments.get(0);
                completedSegments.clear();
                return single;
            }
            File merged = fileManager.mergeSegments(completedSegments, orientationHint);
            completedSegments.clear();
            return merged;
        } catch (IOException e) {
            logger.e("SegmentRecorder", "Segment merge failed, returning last valid segment", e);
            File fallback = null;
            for (int i = completedSegments.size() - 1; i >= 0; i--) {
                File f = completedSegments.get(i);
                if (f.exists() && f.length() > 0 && fallback == null) {
                    fallback = f;
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
            completedSegments.clear();
            return fallback;
        }
    }

    @NonNull
    public Stats getStats() {
        long currentBytes = currentSegmentFile != null && currentSegmentFile.exists()
                ? currentSegmentFile.length() : 0L;
        for (File f : completedSegments) {
            if (f.exists()) currentBytes += f.length();
        }
        return new Stats(videoFrameCount, audioFrameCount, segmentIndex, currentBytes);
    }

    private void openNextMuxerSegment() throws IOException {
        segmentIndex++;
        File segFile = fileManager.createSegmentFile(sessionTag, segmentIndex);
        MediaMuxer muxer = new MediaMuxer(segFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        muxer.setOrientationHint(orientationHint);
        currentSegmentFile = segFile;
        currentMuxer = muxer;
        videoTrackIndex = -1;
        audioTrackIndex = -1;
        muxerStarted = false;
        firstSegmentVideoPtsUs = -1L;

        if (videoOutputFormat != null) {
            videoTrackIndex = muxer.addTrack(videoOutputFormat);
        }
        if (withAudio && audioOutputFormat != null) {
            audioTrackIndex = muxer.addTrack(audioOutputFormat);
        }
        maybeStartMuxerLocked();
    }

    private void maybeStartMuxerLocked() {
        if (muxerStarted || currentMuxer == null) return;
        boolean videoReady = videoTrackIndex != -1;
        boolean audioReady = !withAudio || audioTrackIndex != -1;
        if (videoReady && audioReady) {
            currentMuxer.start();
            muxerStarted = true;
            while (!preStartQueue.isEmpty()) {
                PendingSample s = preStartQueue.poll();
                if (s != null) {
                    writeSampleLocked(s.isVideo, s.data, s.info);
                }
            }
        }
    }

    private void runVideoDrainLoop() {
        MediaCodec codec = videoEncoder;
        if (codec == null) {
            if (videoEosLatch != null) videoEosLatch.countDown();
            return;
        }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (true) {
                int outIdx = codec.dequeueOutputBuffer(info, 15_000L);
                if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (stopRequested && !running) {
                        // Keep draining until EOS or timeout handled by caller
                        continue;
                    }
                } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized (muxerLock) {
                        videoOutputFormat = codec.getOutputFormat();
                        if (currentMuxer != null && videoTrackIndex == -1) {
                            videoTrackIndex = currentMuxer.addTrack(videoOutputFormat);
                            maybeStartMuxerLocked();
                        }
                    }
                } else if (outIdx >= 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0;
                    }
                    if (outBuf != null && info.size > 0) {
                        synchronized (muxerLock) {
                            handleVideoSampleLocked(outBuf, info);
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break;
                    }
                }
            }
        } catch (Exception e) {
            logger.e("SegmentRecorder", "Video drain loop error", e);
        } finally {
            if (videoEosLatch != null) videoEosLatch.countDown();
        }
    }

    private void handleVideoSampleLocked(@NonNull ByteBuffer outBuf, @NonNull MediaCodec.BufferInfo info) {
        long ptsUs = info.presentationTimeUs;
        if (ptsUs <= lastVideoPtsUs && lastVideoPtsUs > 0) {
            ptsUs = lastVideoPtsUs + 1L;
        }
        lastVideoPtsUs = ptsUs;
        info.presentationTimeUs = ptsUs;

        if (firstSegmentVideoPtsUs < 0L) {
            firstSegmentVideoPtsUs = ptsUs;
        }

        // Rotate segment safely on a keyframe every SEGMENT_ROTATION_US (5 minutes)
        boolean isKeyFrame = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
        if (muxerStarted && isKeyFrame && (ptsUs - firstSegmentVideoPtsUs) >= SEGMENT_ROTATION_US) {
            try {
                finalizeCurrentMuxerLocked(true);
                openNextMuxerSegment();
                firstSegmentVideoPtsUs = ptsUs;
                logger.i("SegmentRecorder", "Rotated to segment #" + segmentIndex);
            } catch (IOException e) {
                logger.e("SegmentRecorder", "Segment rotation failed", e);
            }
        }

        if (!muxerStarted) {
            if (preStartQueue.size() < MAX_PRE_MUXER_QUEUE) {
                preStartQueue.add(new PendingSample(true, outBuf, info));
            }
            return;
        }
        writeSampleLocked(true, outBuf, info);
        videoFrameCount++;
    }

    private void runAudioCaptureLoop() {
        AudioRecord rec = audioRecord;
        MediaCodec codec = audioEncoder;
        if (rec == null || codec == null) return;

        byte[] pcmBuffer = new byte[4096];
        try {
            while (running && !stopRequested) {
                int read = rec.read(pcmBuffer, 0, pcmBuffer.length);
                if (read > 0) {
                    int inIdx = codec.dequeueInputBuffer(15_000L);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        if (inBuf != null) {
                            inBuf.clear();
                            int toWrite = Math.min(read, inBuf.remaining());
                            inBuf.put(pcmBuffer, 0, toWrite);
                            long nowUs = currentClockUs();
                            if (nowUs <= lastAudioPtsUs) {
                                nowUs = lastAudioPtsUs + 1L;
                            }
                            lastAudioPtsUs = nowUs;
                            codec.queueInputBuffer(inIdx, 0, toWrite, nowUs, 0);
                        }
                    }
                }
            }
            int eosIdx = codec.dequeueInputBuffer(50_000L);
            if (eosIdx >= 0) {
                long eosUs = Math.max(lastAudioPtsUs + 1L, currentClockUs());
                codec.queueInputBuffer(eosIdx, 0, 0, eosUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            }
        } catch (Exception e) {
            logger.e("SegmentRecorder", "Audio capture loop error", e);
        } finally {
            try {
                rec.stop();
            } catch (Exception ignored) {
            }
        }
    }

    private void runAudioDrainLoop() {
        MediaCodec codec = audioEncoder;
        if (codec == null) {
            if (audioEosLatch != null) audioEosLatch.countDown();
            return;
        }
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (true) {
                int outIdx = codec.dequeueOutputBuffer(info, 15_000L);
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    synchronized (muxerLock) {
                        audioOutputFormat = codec.getOutputFormat();
                        if (currentMuxer != null && audioTrackIndex == -1) {
                            audioTrackIndex = currentMuxer.addTrack(audioOutputFormat);
                            maybeStartMuxerLocked();
                        }
                    }
                } else if (outIdx >= 0) {
                    ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        info.size = 0;
                    }
                    if (outBuf != null && info.size > 0) {
                        synchronized (muxerLock) {
                            if (!muxerStarted) {
                                if (preStartQueue.size() < MAX_PRE_MUXER_QUEUE) {
                                    preStartQueue.add(new PendingSample(false, outBuf, info));
                                }
                            } else {
                                writeSampleLocked(false, outBuf, info);
                                audioFrameCount++;
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break;
                    }
                }
            }
        } catch (Exception e) {
            logger.e("SegmentRecorder", "Audio drain loop error", e);
        } finally {
            if (audioEosLatch != null) audioEosLatch.countDown();
        }
    }

    private void writeSampleLocked(boolean isVideo, @NonNull ByteBuffer data, @NonNull MediaCodec.BufferInfo info) {
        MediaMuxer muxer = currentMuxer;
        if (muxer == null || !muxerStarted) return;
        int track = isVideo ? videoTrackIndex : audioTrackIndex;
        if (track < 0) return;
        try {
            muxer.writeSampleData(track, data, info);
        } catch (Exception e) {
            logger.w("SegmentRecorder", "writeSampleData failed (isVideo=" + isVideo + "): " + e.getMessage());
        }
    }

    private void finalizeCurrentMuxerLocked(boolean keepSegment) {
        MediaMuxer muxer = currentMuxer;
        File seg = currentSegmentFile;
        currentMuxer = null;
        currentSegmentFile = null;
        boolean wasStarted = muxerStarted;
        muxerStarted = false;
        videoTrackIndex = -1;
        audioTrackIndex = -1;
        preStartQueue.clear();

        boolean stopOk = false;
        if (muxer != null) {
            try {
                if (wasStarted) {
                    muxer.stop();
                    stopOk = true;
                }
            } catch (Exception e) {
                logger.e("SegmentRecorder", "MediaMuxer.stop failed", e);
            } finally {
                try {
                    muxer.release();
                } catch (Exception ignored) {
                }
            }
        }

        if (seg != null) {
            if (keepSegment && stopOk && seg.exists() && seg.length() > 0) {
                completedSegments.add(seg);
            } else {
                //noinspection ResultOfMethodCallIgnored
                seg.delete();
            }
        }
    }

    public void releaseInternal() {
        running = false;
        stopRequested = true;
        synchronized (muxerLock) {
            finalizeCurrentMuxerLocked(false);
        }
        releaseCodecsAndAudioOnly();
        deleteAllSegments();
    }

    private void releaseCodecsAndAudioOnly() {
        safeReleaseAudioRecord(audioRecord);
        audioRecord = null;
        safeReleaseCodec(audioEncoder);
        audioEncoder = null;
        safeReleaseCodec(videoEncoder);
        videoEncoder = null;
        if (inputSurface != null) {
            try {
                inputSurface.release();
            } catch (Exception ignored) {
            }
            inputSurface = null;
        }
    }

    private void deleteAllSegments() {
        for (File f : completedSegments) {
            if (f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        completedSegments.clear();
    }

    private long currentClockUs() {
        long ns = realtimeTimestampSource ? SystemClock.elapsedRealtimeNanos() : System.nanoTime();
        return ns / 1000L;
    }

    private static void safeReleaseCodec(@Nullable MediaCodec codec) {
        if (codec != null) {
            try {
                codec.stop();
            } catch (Exception ignored) {
            } finally {
                try {
                    codec.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static void safeReleaseAudioRecord(@Nullable AudioRecord rec) {
        if (rec != null) {
            try {
                rec.stop();
            } catch (Exception ignored) {
            } finally {
                try {
                    rec.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static void awaitQuiet(@Nullable CountDownLatch latch, long timeoutMs) {
        if (latch == null) return;
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void joinQuiet(@Nullable Thread t, long timeoutMs) {
        if (t == null) return;
        try {
            t.join(timeoutMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
