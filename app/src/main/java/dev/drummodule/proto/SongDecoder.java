package dev.drummodule.proto;

import android.content.Context;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Decodes the audio of a song or video file into the engine's file player,
 * with Android's own decoders (MediaExtractor + MediaCodec): MP3, AAC/M4A,
 * WAV, FLAC, Ogg Vorbis, Opus, and the soundtrack of MP4/MKV/WebM videos.
 * Runs on a background thread; the whole song is held in memory as 16-bit
 * stereo at the file's own sample rate (the engine converts the rate).
 */
final class SongDecoder {
    interface Progress {
        void update(double fraction);
    }

    static final class Result {
        double seconds;
        int sampleRate;
        boolean truncated;
        String error; // null when it worked
    }

    private SongDecoder() {}

    static Result decode(Context ctx, Uri uri, Progress progress, AtomicBoolean cancel) {
        Result res = new Result();
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        boolean begun = false;
        try {
            ex.setDataSource(ctx, uri, null);
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) {
                res.error = "No audio track in this file";
                return res;
            }
            ex.selectTrack(track);
            String mime = fmt.getString(MediaFormat.KEY_MIME);
            long durationUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
            int rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int encoding = AudioFormat.ENCODING_PCM_16BIT;

            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            short[] stereo = new short[0];
            boolean inDone = false, outDone = false;
            long lastProgressUs = -1;

            while (!outDone) {
                if (cancel.get()) {
                    res.error = "cancelled";
                    return res;
                }
                if (!inDone) {
                    int in = codec.dequeueInputBuffer(10_000);
                    if (in >= 0) {
                        ByteBuffer b = codec.getInputBuffer(in);
                        int n = b == null ? -1 : ex.readSampleData(b, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(in, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int out = codec.dequeueOutputBuffer(info, 10_000);
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (!begun) {
                        rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    }
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                } else if (out >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(out);
                    if (ob != null && info.size > 0) {
                        if (!begun) {
                            if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) {
                                res.error = "Unsupported decoded format (" + encoding + ")";
                                return res;
                            }
                            SongNative.beginLoad(rate, durationUs * rate / 1_000_000L);
                            begun = true;
                        }
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ob = ob.slice().order(ByteOrder.nativeOrder());
                        int frames = toStereo(ob, encoding, Math.max(1, channels), stereo);
                        if (frames * 2 > stereo.length) {
                            stereo = new short[frames * 2];
                            frames = toStereo(ob, encoding, Math.max(1, channels), stereo);
                        }
                        if (!SongNative.append(stereo, frames)) {
                            res.truncated = true;
                            outDone = true;
                        }
                        if (durationUs > 0 && info.presentationTimeUs - lastProgressUs > 500_000) {
                            lastProgressUs = info.presentationTimeUs;
                            progress.update(Math.min(1.0, info.presentationTimeUs / (double) durationUs));
                        }
                    }
                    codec.releaseOutputBuffer(out, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                }
            }
            if (!begun) {
                res.error = "The file decoded to no audio";
                return res;
            }
            res.seconds = SongNative.finishLoad();
            begun = false;
            res.sampleRate = rate;
            if (res.seconds <= 0) res.error = "The file decoded to no audio";
            return res;
        } catch (Exception | OutOfMemoryError e) {
            res.error = "Couldn't read the file: " + e.getMessage();
            return res;
        } finally {
            if (begun) SongNative.cancelLoad();
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Exception ignored) {
                }
                codec.release();
            }
            ex.release();
        }
    }

    /**
     * Converts one decoded buffer to interleaved 16-bit stereo. Mono is copied
     * to both sides; with more than two channels the first two (front left
     * and right in Android's order) are kept. Returns the frame count; writes
     * nothing if dst is too small.
     */
    private static int toStereo(ByteBuffer b, int encoding, int channels, short[] dst) {
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            FloatBuffer f = b.asFloatBuffer();
            int frames = f.remaining() / channels;
            if (frames * 2 > dst.length) return frames;
            for (int i = 0; i < frames; i++) {
                float l = f.get(i * channels), r = channels > 1 ? f.get(i * channels + 1) : l;
                dst[2 * i] = toShort(l);
                dst[2 * i + 1] = toShort(r);
            }
            return frames;
        }
        ShortBuffer s = b.asShortBuffer();
        int frames = s.remaining() / channels;
        if (frames * 2 > dst.length) return frames;
        if (channels == 2) {
            s.get(dst, 0, frames * 2);
        } else {
            for (int i = 0; i < frames; i++) {
                short l = s.get(i * channels), r = channels > 1 ? s.get(i * channels + 1) : l;
                dst[2 * i] = l;
                dst[2 * i + 1] = r;
            }
        }
        return frames;
    }

    private static short toShort(float v) {
        float c = Math.max(-1f, Math.min(1f, v));
        return (short) Math.round(c * 32767f);
    }
}
