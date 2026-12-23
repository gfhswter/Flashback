package com.moulberry.flashback.sound;

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.mojang.blaze3d.audio.Channel;
import com.mojang.blaze3d.audio.Library;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ReplayUI;
import net.minecraft.client.sounds.ChannelAccess;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.AL11;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public class FlashbackAudioManager {

    /** One file after another: the reader has only 10 native slots, and more of them at once end the game. */
    private static final ExecutorService READER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Flashback sound reader");
        thread.setDaemon(true);
        return thread;
    });

    private static final LoadingCache<Path, CompletableFuture<FlashbackAudioBuffer>> audioBufferCache = CacheBuilder.newBuilder()
            .weakValues()
            .build(new CacheLoader<>() {
                @Override
                public CompletableFuture<FlashbackAudioBuffer> load(@NotNull Path path) {
                    return CompletableFuture.supplyAsync(() -> {
                        try {
                            FlashbackAudioBuffer loaded = FlashbackAudioBuffer.load(path);
                            if (loaded != null) return loaded;
                        } catch (Exception e) {
                            Flashback.LOGGER.error("Unable to load the sound {}", path, e);
                        }
                        return FlashbackAudioBuffer.EMPTY;
                    }, READER);
                }
            });

    /** Read in the background: a timeline full of voices would stop the picture for as long as it takes to read them all. */
    public static CompletableFuture<FlashbackAudioBuffer> getBuffer(Path path) {
        return audioBufferCache.getUnchecked(path);
    }

    public static void invalidateLoadedBuffers() {
        for (CompletableFuture<FlashbackAudioBuffer> loading : audioBufferCache.asMap().values()) {
            // What is still being read has nothing to give back yet
            FlashbackAudioBuffer audioBuffer = loading.getNow(null);
            if (audioBuffer != null) audioBuffer.invalidate(true);
        }
    }

    /**
     * The sound engine starts anew after every reload of the resource packs, and the channels of the old one are gone.
     * A sound that is still wanted gets a new channel the next time it is played.
     */
    public static void forgetChannels() {
        for (PlayingAudioInstance instance : instances) {
            instance.channelHandle = null;
        }
    }

    private static class PlayingAudioInstance {
        private final FlashbackAudioBuffer audioBuffer;
        private ChannelAccess.ChannelHandle channelHandle;
        private int startTick;
        private float seconds;
        private float speed = 1.0f;
        private int condensing = 1;
        private boolean claimed = false;

        public PlayingAudioInstance(FlashbackAudioBuffer audioBuffer) {
            this.audioBuffer = audioBuffer;
        }

        /** Nothing to do for a sound that got no channel, or whose channel went away with the old sound engine. */
        private void onChannel(Consumer<Channel> action) {
            ChannelAccess.ChannelHandle handle = this.channelHandle;
            if (handle != null) {
                handle.execute(action);
            }
        }
    }

    private static final float MAX_SPEED = 64f;
    private static final List<PlayingAudioInstance> instances = new ArrayList<>();
    private static boolean handling = false;
    private static final int TRIES_BEFORE_MESSAGE = 30;
    private static int triesWithoutChannel = 0;
    /** Seconds the sound is away from the tick the keyframes were read at: a cut may be drawn a moment off the clock. */
    private static float shift = 0.0f;

    public static void setShift(float seconds) {
        shift = seconds;
    }

    public static void startHandling() {
        if (handling) {
            throw new IllegalStateException();
        }
        handling = true;
    }

    public static void finishHandling() {
        if (!handling) {
            throw new IllegalStateException();
        }
        handling = false;

        for (PlayingAudioInstance instance : instances) {
            if (!instance.claimed) {
                instance.onChannel(Channel::stop);
            }
            instance.claimed = false;
        }
    }

    public static void playAt(SoundEngine soundEngine, FlashbackAudioBuffer audioBuffer, int startTick, float seconds, float speed) {
        if (!handling) {
            return;
        }

        seconds = Math.max(0.0f, seconds + shift * speed);
        PlayingAudioInstance instance = findMatchingInstance(audioBuffer, startTick, seconds);
        if (instance == null) {
            instance = new PlayingAudioInstance(audioBuffer);
            instances.add(instance);
        }

        float offset = seconds;
        float clampedSpeed = Math.max(0.1f, Math.min(MAX_SPEED, speed));
        int condensing = audioBuffer.condensing(clampedSpeed);
        boolean updateSpeed = instance.speed != clampedSpeed;
        boolean updateBuffer = instance.condensing != condensing;
        // Seconds of the sound. At 20x a frame alone is a third of one, so what counts is how long it lasts for the viewer
        float allowedDrift = updateSpeed ? 0.05f : 0.05f * Math.max(1f, clampedSpeed);
        instance.startTick = startTick;
        instance.seconds = seconds;
        instance.speed = clampedSpeed;
        instance.condensing = condensing;
        instance.claimed = true;

        if (instance.channelHandle == null || instance.channelHandle.isStopped()) {
            var channelAccess = soundEngine.channelAccess;
            var handleFuture = channelAccess.createHandle(Library.Pool.STATIC);
            instance.channelHandle = handleFuture.join();
            if (instance.channelHandle == null) {
                // Right after a reload the first try may fail, the next frame tries again
                if (++triesWithoutChannel >= TRIES_BEFORE_MESSAGE) {
                    ReplayUI.setInfoOverlay("Unable to play audio: out of channels");
                }
                return;
            }
            triesWithoutChannel = 0;
            instance.channelHandle.execute(channel -> {
                channel.setPitch(clampedSpeed);
                channel.setVolume(1.0f);
                channel.disableAttenuation();

                channel.setLooping(false);
                channel.setSelfPosition(Vec3.ZERO);
                channel.setRelative(false);

                playFrom(channel, audioBuffer, condensing, offset);
            });
        } else {
            instance.channelHandle.execute(channel -> {
                if (updateSpeed) {
                    channel.setPitch(clampedSpeed);
                }

                if (updateBuffer) {
                    channel.stop();
                    playFrom(channel, audioBuffer, condensing, offset);
                    return;
                }

                channel.unpause();

                float secOffset = AL10.alGetSourcef(channel.source, AL11.AL_SEC_OFFSET);
                if (Math.abs(secOffset - offset) > allowedDrift) {
                    AL10.alSourcef(channel.source, AL11.AL_SEC_OFFSET, offset);
                }
            });
        }
    }

    private static void playFrom(Channel channel, FlashbackAudioBuffer audioBuffer, int condensing, float offset) {
        AL10.alGetError(); // Discard error
        channel.attachStaticBuffer(audioBuffer.soundBuffer(condensing));
        if (AL10.alGetError() != AL10.AL_NO_ERROR) {
            Flashback.LOGGER.error("Error attaching sound buffer, invalidating and trying again");
            audioBuffer.invalidate(false);

            channel.attachStaticBuffer(audioBuffer.soundBuffer(condensing));
            if (AL10.alGetError() != AL10.AL_NO_ERROR) {
                Flashback.LOGGER.error("Error attaching sound buffer a second time... bailing");
                return;
            }
        }

        AL10.alSourcef(channel.source, AL11.AL_SEC_OFFSET, offset);

        channel.play();
    }

    private static @Nullable PlayingAudioInstance findMatchingInstance(FlashbackAudioBuffer audioBuffer, int startTick, float seconds) {
        if (instances.isEmpty()) {
            return null;
        }

        for (PlayingAudioInstance instance : instances) {
            if (instance.audioBuffer != audioBuffer || instance.claimed) {
                continue;
            }
            if (instance.startTick == startTick) {
                return instance;
            }
        }

        float bestSecondsDelta = Float.MAX_VALUE;
        PlayingAudioInstance bestInstance = null;

        for (PlayingAudioInstance instance : instances) {
            if (instance.audioBuffer != audioBuffer || instance.claimed) {
                continue;
            }

            float delta = Math.abs(instance.seconds - seconds);
            if (delta < bestSecondsDelta) {
                bestSecondsDelta = delta;
                bestInstance = instance;
            }
        }

        return bestInstance;
    }

    public static void stopAll() {
        if (handling) {
            throw new IllegalStateException();
        }

        for (PlayingAudioInstance instance : instances) {
            instance.onChannel(Channel::stop);
        }
        instances.clear();
    }

    public static void pauseAll() {
        if (handling) {
            throw new IllegalStateException();
        }

        for (PlayingAudioInstance instance : instances) {
            instance.onChannel(Channel::pause);
        }
    }

}
