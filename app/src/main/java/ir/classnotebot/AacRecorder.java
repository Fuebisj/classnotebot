package ir.classnotebot;

import android.annotation.SuppressLint;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Process;

import java.io.File;
import java.nio.ByteBuffer;

/**
 * Internal audio capture -> AAC-LC -> M4A.
 *
 * Pipeline:
 *   AudioPlaybackCaptureConfiguration -> AudioRecord -> MediaCodec -> MediaMuxer
 *
 * Also computes a running RMS level so the caller can implement silence-based
 * auto-stop without decoding the encoded stream again.
 *
 * Shutdown matters here: the encoder still holds a few hundred milliseconds of
 * audio when recording stops, so after the end-of-stream marker the output is
 * drained with a real timeout until the encoder reports EOS. Draining with a
 * zero timeout, as this once did, closed the muxer early and clipped the tail
 * of every recording.
 */
@SuppressLint("MissingPermission")
public class AacRecorder {

    public interface Listener {
        /** rms is 0..32767 on the PCM16 scale. */
        void onLevel(double rms, long elapsedMs, long bytesWritten);
        void onError(String stage, Throwable t);
        void onFinished(File file, long durationMs);
    }

    private final MediaProjection projection;
    private final File outFile;
    private final int sampleRate;
    private final int channels;
    private final int bitrate;
    private final boolean ownUidOnly;
    private final Listener listener;

    private volatile boolean running = false;
    private Thread worker;

    private AudioRecord record;
    private MediaCodec codec;
    private MediaMuxer muxer;
    private int trackIndex = -1;
    private boolean muxerStarted = false;
    private boolean sawEos = false;

    public AacRecorder(MediaProjection projection,
                       File outFile,
                       int sampleRate,
                       int channels,
                       int bitrate,
                       boolean ownUidOnly,
                       Listener listener) {
        this.projection = projection;
        this.outFile = outFile;
        this.sampleRate = sampleRate;
        this.channels = channels;
        this.bitrate = bitrate;
        this.ownUidOnly = ownUidOnly;
        this.listener = listener;
    }

    public boolean isRunning() {
        return running;
    }

    public File getOutputFile() {
        return outFile;
    }

    public void start() throws Exception {
        if (Build.VERSION.SDK_INT < 29) {
            throw new UnsupportedOperationException(
                    "AudioPlaybackCapture requires Android 10 (API 29). This device is API "
                            + Build.VERSION.SDK_INT);
        }

        AudioPlaybackCaptureConfiguration.Builder capBuilder =
                new AudioPlaybackCaptureConfiguration.Builder(projection);

        if (ownUidOnly) {
            // Only this app's own WebView audio. Cleaner, but on some WebView
            // builds media is rendered in an isolated process with a different
            // uid, so this can yield silence. Default is false.
            capBuilder.addMatchingUid(Process.myUid());
        } else {
            capBuilder.addMatchingUsage(AudioAttributes.USAGE_MEDIA);
            capBuilder.addMatchingUsage(AudioAttributes.USAGE_UNKNOWN);
            capBuilder.addMatchingUsage(AudioAttributes.USAGE_GAME);
        }

        int channelMask = (channels == 1)
                ? AudioFormat.CHANNEL_IN_MONO
                : AudioFormat.CHANNEL_IN_STEREO;

        AudioFormat format = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(channelMask)
                .build();

        int minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minBuf <= 0) minBuf = sampleRate * channels * 2; // 1 second fallback
        int bufferSize = Math.max(minBuf * 4, sampleRate * channels * 2);

        record = new AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setAudioPlaybackCaptureConfig(capBuilder.build())
                .build();

        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            throw new IllegalStateException("AudioRecord failed to initialise (state="
                    + record.getState() + "). BlueStacks may not implement AudioPlaybackCapture.");
        }

        MediaFormat encFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels);
        encFormat.setInteger(MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC);
        encFormat.setInteger(MediaFormat.KEY_BIT_RATE, bitrate);
        encFormat.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32768);

        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
        codec.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
        codec.start();

        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        muxer = new MediaMuxer(outFile.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);

        running = true;
        sawEos = false;
        record.startRecording();

        worker = new Thread(this::loop, "aac-recorder");
        worker.setPriority(Thread.MAX_PRIORITY);
        worker.start();
    }

    private void loop() {
        long startNs = System.nanoTime();
        long totalSamples = 0;
        long bytesWritten = 0;
        byte[] buf = new byte[4096];
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        long lastReport = 0;

        try {
            while (running) {
                int read = record.read(buf, 0, buf.length);
                if (read > 0) {
                    // ---- level metering (RMS on PCM16 little endian) ----
                    double sum = 0;
                    int samples = read / 2;
                    for (int i = 0; i + 1 < read; i += 2) {
                        short s = (short) ((buf[i] & 0xff) | (buf[i + 1] << 8));
                        sum += (double) s * s;
                    }
                    double rms = samples > 0 ? Math.sqrt(sum / samples) : 0;

                    // ---- feed encoder ----
                    int inIdx = codec.dequeueInputBuffer(10000);
                    if (inIdx >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIdx);
                        if (inBuf != null) {
                            inBuf.clear();
                            inBuf.put(buf, 0, read);
                            long ptsUs = totalSamples * 1000000L / (sampleRate * channels);
                            codec.queueInputBuffer(inIdx, 0, read, ptsUs, 0);
                            totalSamples += read / 2;
                        }
                    }

                    bytesWritten += drain(info, 0);

                    long elapsed = (System.nanoTime() - startNs) / 1000000L;
                    if (elapsed - lastReport > 1000) {
                        lastReport = elapsed;
                        if (listener != null) listener.onLevel(rms, elapsed, bytesWritten);
                    }
                } else if (read < 0) {
                    throw new IllegalStateException("AudioRecord.read returned " + read);
                }
            }

            // Tell the encoder there is no more input.
            int inIdx = codec.dequeueInputBuffer(200000);
            if (inIdx >= 0) {
                codec.queueInputBuffer(inIdx, 0, 0,
                        totalSamples * 1000000L / (sampleRate * channels),
                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            }

            // Keep draining until the encoder confirms EOS, so the last seconds
            // of the class are not thrown away.
            long deadline = System.currentTimeMillis() + 5000;
            while (!sawEos && System.currentTimeMillis() < deadline) {
                bytesWritten += drain(info, 50000);
            }

        } catch (Throwable t) {
            if (listener != null) listener.onError("record-loop", t);
        } finally {
            long durationMs = (System.nanoTime() - startNs) / 1000000L;
            cleanup();
            if (listener != null) listener.onFinished(outFile, durationMs);
        }
    }

    /** Returns number of encoded bytes muxed in this pass. */
    private long drain(MediaCodec.BufferInfo info, long timeoutUs) {
        long written = 0;
        while (true) {
            int outIdx = codec.dequeueOutputBuffer(info, timeoutUs);
            if (outIdx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                break;
            } else if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (!muxerStarted) {
                    trackIndex = muxer.addTrack(codec.getOutputFormat());
                    muxer.start();
                    muxerStarted = true;
                }
            } else if (outIdx >= 0) {
                ByteBuffer outBuf = codec.getOutputBuffer(outIdx);
                if (outBuf != null && info.size > 0 && muxerStarted
                        && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    outBuf.position(info.offset);
                    outBuf.limit(info.offset + info.size);
                    muxer.writeSampleData(trackIndex, outBuf, info);
                    written += info.size;
                }
                codec.releaseOutputBuffer(outIdx, false);
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    sawEos = true;
                    break;
                }
            }
        }
        return written;
    }

    public void stop() {
        running = false;
    }

    private void cleanup() {
        try { if (record != null) { record.stop(); record.release(); } } catch (Throwable ignored) {}
        try { if (codec != null) { codec.stop(); codec.release(); } } catch (Throwable ignored) {}
        try {
            if (muxer != null) {
                if (muxerStarted) muxer.stop();
                muxer.release();
            }
        } catch (Throwable ignored) {}
        record = null;
        codec = null;
        muxer = null;
        muxerStarted = false;
    }
}
