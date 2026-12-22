package com.moulberry.flashback.sound;

import com.mojang.blaze3d.audio.SoundBuffer;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.GlobalCleaner;
import net.minecraft.client.Minecraft;
import org.jetbrains.annotations.Nullable;

import javax.sound.sampled.AudioFormat;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class FlashbackAudioBuffer {

    public static FlashbackAudioBuffer EMPTY = new FlashbackAudioBuffer(48000, new byte[0], ByteBuffer.allocateDirect(0),
            new AudioFormat(48000, 8, 1, true, false));

    private static final float LOWEST_DEVICE_RATE = 44100f;
    private static final float MAX_STEP = 10f;

    private static class InnerCleanableState implements Runnable {
        /** By how many samples are averaged into one, see {@link #condensing}. */
        private final Map<Integer, SoundBuffer> soundBuffers = new ConcurrentHashMap<>();

        @Override
        public void run() {
            if (this.soundBuffers.isEmpty()) {
                return;
            }

            List<SoundBuffer> soundBuffers = List.copyOf(this.soundBuffers.values());
            this.soundBuffers.clear();

            Minecraft.getInstance().execute(() -> {
                Flashback.LOGGER.info("Releasing audio buffer data because it's no longer used");
                soundBuffers.forEach(SoundBuffer::discardAlBuffer);
            });
        }
    }

    public final int sampleRate;
    private final ByteBuffer rawAudioData;
    private final AudioFormat format;
    private final byte[] waveform;
    private final InnerCleanableState innerState;

    private byte[] averagedWaveform = null;

    public FlashbackAudioBuffer(int sampleRate, byte[] waveform, ByteBuffer rawAudioData, AudioFormat audioFormat) {
        this.sampleRate = sampleRate;
        this.waveform = waveform;
        this.rawAudioData = rawAudioData;
        this.format = audioFormat;

        InnerCleanableState innerCleanableState = new InnerCleanableState();
        GlobalCleaner.INSTANCE.register(this, innerCleanableState);
        this.innerState = innerCleanableState;
    }

    public void invalidate(boolean discard) {
        List<SoundBuffer> soundBuffers = List.copyOf(this.innerState.soundBuffers.values());
        this.innerState.soundBuffers.clear();

        if (discard) {
            soundBuffers.forEach(SoundBuffer::discardAlBuffer);
        }
    }

    /**
     * OpenAL Soft takes any pitch, but never steps over more than 10 samples of a sound for one it plays.
     * Faster than that the sound has to have fewer samples a second. The result is how many are averaged into one.
     */
    public int condensing(float speed) {
        return Math.max(1, (int) Math.ceil(speed * this.sampleRate / LOWEST_DEVICE_RATE / MAX_STEP));
    }

    public SoundBuffer soundBuffer(int condensing) {
        return this.innerState.soundBuffers.computeIfAbsent(condensing, this::createSoundBuffer);
    }

    private SoundBuffer createSoundBuffer(int condensing) {
        if (condensing <= 1) {
            return new SoundBuffer(this.rawAudioData, this.format);
        }

        int channels = this.format.getChannels();
        int bytes = this.format.getSampleSizeInBits() / 8;
        int frameSize = channels * bytes;
        ByteBuffer source = this.rawAudioData.duplicate().order(this.rawAudioData.order());
        int start = source.position();
        int frames = source.remaining() / frameSize / condensing;
        ByteBuffer condensed = ByteBuffer.allocateDirect(frames * frameSize).order(source.order());

        for (int frame = 0; frame < frames; frame++) {
            for (int channel = 0; channel < channels; channel++) {
                int total = 0;
                for (int i = 0; i < condensing; i++) {
                    int index = start + (frame * condensing + i) * frameSize + channel * bytes;
                    total += bytes == 2 ? source.getShort(index) : source.get(index);
                }
                if (bytes == 2) {
                    condensed.putShort((short) (total / condensing));
                } else {
                    condensed.put((byte) (total / condensing));
                }
            }
        }
        condensed.flip();

        // The same number of seconds, so offsets and speeds stay what they are
        return new SoundBuffer(condensed, new AudioFormat(this.format.getSampleRate() / condensing,
            this.format.getSampleSizeInBits(), channels, true, this.format.isBigEndian()));
    }

    public float durationInSeconds() {
        return this.waveform.length / (float) this.sampleRate;
    }

    public byte[] getAveragedWaveform(int length) {
        if (this.waveform.length == length) {
            return this.waveform;
        } else if (this.averagedWaveform != null && this.averagedWaveform.length == length) {
            return this.averagedWaveform;
        } else {
            this.averagedWaveform = new byte[length];

            if (length == 0) {
                return this.averagedWaveform;
            }
            if (length > this.waveform.length) {
                System.arraycopy(this.waveform, 0, this.averagedWaveform, 0, this.waveform.length);
                return this.averagedWaveform;
            }

            for (int i = 0; i < length; i++) {
                int from = (int)((long)i * this.waveform.length / length);
                int to = Math.min(this.waveform.length, (int)((long)(i+1) * this.waveform.length / length));

                if (to > from) {
                    long total = 0;
                    for (int j = from; j < to; j++) {
                        total += (int) this.waveform[j] - (int) Byte.MIN_VALUE;
                    }
                    this.averagedWaveform[i] = (byte)(total / (to - from) + Byte.MIN_VALUE);
                }
            }

            return this.averagedWaveform;
        }
    }

    @Nullable
    static FFmpegAudioReader.RawAudioData readRaw(Path path) {
        try (InputStream inputStream = new BufferedInputStream(Files.newInputStream(path))) {
            return FFmpegAudioReader.read(inputStream);
        } catch (IOException e) {
            e.printStackTrace();
        }
        return null;
    }

    @Nullable
    static FlashbackAudioBuffer load(Path path) {
        FFmpegAudioReader.RawAudioData rawData = readRaw(path);

        if (rawData == null) {
            return null;
        }

        ByteBuffer byteBuffer = rawData.byteBuffer();
        AudioFormat format = rawData.audioFormat();

        byteBuffer = byteBuffer.order(format.isBigEndian() ? ByteOrder.BIG_ENDIAN : ByteOrder.LITTLE_ENDIAN);

        int channels = format.getChannels();

        if (channels != 1 && channels != 2) {
            throw new RuntimeException("Unsupported channel count");
        }

        int bits = format.getSampleSizeInBits();
        if (bits != 8 && bits != 16) {
            throw new RuntimeException("Unsupported sample size");
        }

        if (format.getEncoding() != AudioFormat.Encoding.PCM_SIGNED) {
            throw new RuntimeException("Encoding must be PCM_SIGNED");
        }

        boolean stereo = channels == 2;
        boolean readShort = bits == 16;

        int sampleCount = byteBuffer.remaining() / format.getFrameSize();

        byte[] waveform = new byte[sampleCount];

        float maxAmplitude = 1;

        // Average over a 25ms window to avoid single outlier samples from
        // compressing the entire waveform
        int amplitudeSampleWindow = (int) Math.ceil(format.getSampleRate() / 40);

        while (byteBuffer.hasRemaining()) {
            long totalAmplitude = 0;
            int totalSamples = 0;
            for (int i = 0; i < amplitudeSampleWindow && byteBuffer.hasRemaining(); i++) {
                if (readShort) {
                    totalAmplitude += Math.abs(byteBuffer.getShort());
                } else {
                    totalAmplitude += Math.abs(byteBuffer.get());
                }
                totalSamples += 1;
            }
            float amplitudeOverWindow = (float)((double) totalAmplitude / totalSamples);
            maxAmplitude = Math.max(maxAmplitude, amplitudeOverWindow);
        }

        byteBuffer.position(0);

        for (int i = 0; i < sampleCount; i++) {
            if (readShort) {
                float v = Math.abs(byteBuffer.getShort()) / maxAmplitude;
                if (stereo) {
                    float other = Math.abs(byteBuffer.getShort()) / maxAmplitude;
                    v = (v + other)/2;
                }
                waveform[i] = (byte) (Math.max(0, Math.min(255, v * 255)) + Byte.MIN_VALUE);
            } else {
                float v = Math.abs(byteBuffer.get()) / maxAmplitude;
                if (stereo) {
                    float other = Math.abs(byteBuffer.get()) / maxAmplitude;
                    v = (v + other)/2;
                }
                waveform[i] = (byte) (Math.max(0, Math.min(255, v * 255)) + Byte.MIN_VALUE);
            }
        }

        byteBuffer.position(0);

        return new FlashbackAudioBuffer((int) format.getSampleRate(), waveform, byteBuffer, format);
    }

}
