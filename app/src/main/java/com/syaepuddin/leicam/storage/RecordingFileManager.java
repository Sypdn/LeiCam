package com.syaepuddin.leicam.storage;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMuxer;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class RecordingFileManager {
    private static final int COPY_BUFFER_BYTES = 1024 * 1024;
    private final File tempDir;

    public RecordingFileManager(@NonNull Context context) {
        this.tempDir = new File(context.getCacheDir(), "video_segments");
        if (!this.tempDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            this.tempDir.mkdirs();
        }
    }

    @NonNull
    public File createTempVideoFile() {
        String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(new Date());
        return new File(tempDir, "SEG_" + stamp + ".mp4");
    }

    @NonNull
    public File createSegmentFile(@NonNull String sessionTag, int segmentIndex) {
        return new File(tempDir, "SEG_" + sessionTag + "_P" + String.format(Locale.US, "%03d", segmentIndex) + ".mp4");
    }

    @NonNull
    public File mergeSegments(
            @NonNull List<File> segments,
            int orientationHint
    ) throws IOException {
        if (segments.size() == 1) {
            return segments.get(0);
        }
        File merged = createTempVideoFile();
        MediaMuxer muxer = null;
        boolean muxerStarted = false;
        try {
            muxer = new MediaMuxer(merged.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            muxer.setOrientationHint(orientationHint);

            int outVideoTrack = -1;
            int outAudioTrack = -1;
            long videoPtsOffsetUs = 0L;
            long audioPtsOffsetUs = 0L;
            ByteBuffer buffer = ByteBuffer.allocateDirect(COPY_BUFFER_BYTES);
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();

            for (File seg : segments) {
                if (!seg.exists() || seg.length() <= 0) {
                    continue;
                }
                MediaExtractor extractor = new MediaExtractor();
                try {
                    extractor.setDataSource(seg.getAbsolutePath());
                    int srcVideoTrack = -1;
                    int srcAudioTrack = -1;
                    for (int i = 0; i < extractor.getTrackCount(); i++) {
                        MediaFormat fmt = extractor.getTrackFormat(i);
                        String mime = fmt.getString(MediaFormat.KEY_MIME);
                        if (mime != null && mime.startsWith("video/") && srcVideoTrack == -1) {
                            srcVideoTrack = i;
                            if (!muxerStarted) {
                                outVideoTrack = muxer.addTrack(fmt);
                            }
                        } else if (mime != null && mime.startsWith("audio/") && srcAudioTrack == -1) {
                            srcAudioTrack = i;
                            if (!muxerStarted) {
                                outAudioTrack = muxer.addTrack(fmt);
                            }
                        }
                    }
                    if (!muxerStarted) {
                        if (outVideoTrack == -1) {
                            throw new IOException("No video track found in segment " + seg.getName());
                        }
                        muxer.start();
                        muxerStarted = true;
                    }

                    long segMaxVideoPts = 0L;
                    if (srcVideoTrack != -1 && outVideoTrack != -1) {
                        extractor.selectTrack(srcVideoTrack);
                        while (true) {
                            buffer.clear();
                            int size = extractor.readSampleData(buffer, 0);
                            if (size < 0) break;
                            long sampleTime = extractor.getSampleTime();
                            segMaxVideoPts = Math.max(segMaxVideoPts, sampleTime);
                            info.offset = 0;
                            info.size = size;
                            info.presentationTimeUs = videoPtsOffsetUs + sampleTime;
                            info.flags = mapExtractorFlags(extractor.getSampleFlags());
                            muxer.writeSampleData(outVideoTrack, buffer, info);
                            extractor.advance();
                        }
                        extractor.unselectTrack(srcVideoTrack);
                        videoPtsOffsetUs += segMaxVideoPts + 33_333L;
                    }

                    long segMaxAudioPts = 0L;
                    if (srcAudioTrack != -1 && outAudioTrack != -1) {
                        extractor.selectTrack(srcAudioTrack);
                        while (true) {
                            buffer.clear();
                            int size = extractor.readSampleData(buffer, 0);
                            if (size < 0) break;
                            long sampleTime = extractor.getSampleTime();
                            segMaxAudioPts = Math.max(segMaxAudioPts, sampleTime);
                            info.offset = 0;
                            info.size = size;
                            info.presentationTimeUs = audioPtsOffsetUs + sampleTime;
                            info.flags = mapExtractorFlags(extractor.getSampleFlags());
                            muxer.writeSampleData(outAudioTrack, buffer, info);
                            extractor.advance();
                        }
                        extractor.unselectTrack(srcAudioTrack);
                        audioPtsOffsetUs += segMaxAudioPts + 21_333L;
                    }
                } finally {
                    extractor.release();
                }
            }

            if (!muxerStarted) {
                throw new IOException("No valid samples to merge");
            }
            muxer.stop();
            muxerStarted = false;

            for (File seg : segments) {
                //noinspection ResultOfMethodCallIgnored
                seg.delete();
            }
            return merged;
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            merged.delete();
            throw (e instanceof IOException) ? (IOException) e : new IOException("Segment merge failed", e);
        } finally {
            if (muxer != null) {
                if (muxerStarted) {
                    try {
                        muxer.stop();
                    } catch (Exception ignored) {
                    }
                }
                try {
                    muxer.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static int mapExtractorFlags(int extractorFlags) {
        int flags = 0;
        if ((extractorFlags & MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            flags |= MediaCodec.BUFFER_FLAG_KEY_FRAME;
        }
        return flags;
    }

    public void cleanupOrphanedSegments() {
        File[] files = tempDir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (f.isFile()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }
}
