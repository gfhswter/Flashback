package com.moulberry.flashback.exporting;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.GpuSurface;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.SurfaceException;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.moulberry.flashback.*;
import com.moulberry.flashback.combo_options.ExportProjection;
import com.moulberry.flashback.combo_options.VideoContainer;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.editor.ui.windows.ExportDoneWindow;
import com.moulberry.flashback.exporting.taskbar.TaskbarManager;
import com.moulberry.flashback.ext.WindowExt;
import com.moulberry.flashback.keyframe.change.KeyframeChangeTickrate;
import com.moulberry.flashback.keyframe.handler.KeyframeHandler;
import com.moulberry.flashback.keyframe.handler.MinecraftKeyframeHandler;
import com.moulberry.flashback.keyframe.handler.TickrateKeyframeCapture;
import com.moulberry.flashback.sound.FlashbackAudioManager;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.visuals.FilmTerrain;
import com.moulberry.flashback.visuals.AccurateEntityPositionHandler;
import com.moulberry.flashback.visuals.FlashbackDrawBuffer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.rendertype.OutputTarget;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.multiplayer.ServerReconfigScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.bytedeco.ffmpeg.global.avutil;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.openal.SOFTLoopback;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

public class ExportJob {

    private static final Vector4f EMPTY_CLEAR_COLOUR = new Vector4f(0);

    private final ExportSettings settings;

    private boolean running = false;
    private boolean shouldChangeFramebufferSize = false;
    private long lastRenderMillis;
    private long escapeCancelStartMillis = -1;
    private long renderStartTime;

    private final Random particleRandom;
    private long currentClientTickSeed = 0L;
    private long currentInitialEntityTickSeed = 0L;

    private boolean showingDebug = false;
    private boolean pressedDebugKey = false;
    private long serverTickTimeNanos = 0;
    private long clientTickTimeNanos = 0;
    private long renderTimeNanos = 0;
    private long encodeTimeNanos = 0;
    private boolean patreonLinkClicked = false;

    private int extraDummyFrames = 0;

    public int progressCount = 0;
    public int progressOutOf = 0;

    private double currentTickDouble = 0.0;

    private double audioSamples = 0.0;
    private volatile Thread waitingForServer = null;
    private long settleTimeNanos = 0;
    private int settledCuts = 0;

    private final AtomicBoolean finishedServerTick = new AtomicBoolean(false);

    private NativeImage firstFrame = null;
    private int writtenFrames = 0;

    public Runnable saveDepthAfterLevel = null;

    public ExportJob(ExportSettings settings) {
        this.settings = settings;
        this.particleRandom = this.settings.resetRng() ? new Random(2000) : null;
    }

    public boolean isRunning() {
        return this.running;
    }

    public void onFinishedServerTick() {
        this.finishedServerTick.set(true);
        LockSupport.unpark(this.waitingForServer);
    }

    public boolean shouldChangeFramebufferSize() {
        return this.running && this.shouldChangeFramebufferSize;
    }

    public int getWidth() {
        int resolutionX = this.settings.resolutionX();

        ExportProjection projection = this.settings.projection();
        if (projection == ExportProjection.CUBE_MAP) {
            resolutionX = (resolutionX + 3)/4;
        }

        if (this.settings.ssaa()) {
            resolutionX *= 2;
        }

        return resolutionX;
    }

    public int getHeight() {
        int resolutionY = this.settings.resolutionY();

        ExportProjection projection = this.settings.projection();
        if (projection == ExportProjection.CUBE_MAP) {
            resolutionY = (resolutionY + 2)/3;
        }

        if (this.settings.ssaa()) {
            resolutionY *= 2;
        }

        return resolutionY;
    }

    public double getCurrentTickDouble() {
        return this.currentTickDouble;
    }

    public Random getParticleRandom() {
        return this.particleRandom;
    }

    public long getSeedForCurrentClientTick() {
        return this.currentClientTickSeed;
    }

    public long getInitialEntitySeedForCurrentClientTick() {
        this.currentInitialEntityTickSeed += 1;
        return this.currentInitialEntityTickSeed;
    }

    public ExportSettings getSettings() {
        return this.settings;
    }

    /** The replay is gone in the middle of the export, and the tick it waits for will never come. */
    private static final class ReplayEndedException extends RuntimeException {
        private ReplayEndedException(int tick) {
            super("The replay ended while the export waited for tick " + tick);
        }
    }

    private record TempFileInfo(String name, Path file, Path folder) {}

    public void run() {
        com.moulberry.flashback.utils.ShortWaits.allow();
        ReplayServer replayServer = Flashback.getReplayServer();
        if (this.running || replayServer == null) {
            throw new IllegalStateException("run() called twice");
        }
        this.running = true;
        Minecraft.getInstance().mouseHandler.releaseMouse();
        Minecraft.getInstance().getSoundManager().stop();
        Minecraft.getInstance().getSoundManager().tick(true);

        TaskbarManager.launchTaskbarManager();

        UUID uuid = UUID.randomUUID();

        TempFileInfo tempFileInfo = null;
        if (!this.settings.container().isImageSequence() || this.settings.pngSequenceFormat() == null) {
            String tempFileName = "replay_export_temp/" + uuid + "." + this.settings.container().extension();
            Path exportTempFile = Path.of(tempFileName);
            Path exportTempFolder = exportTempFile.getParent();
            tempFileInfo = new TempFileInfo(tempFileName, exportTempFile, exportTempFolder);
        }
        boolean keepTempFile = false;

        int oldGuiScale = Minecraft.getInstance().options.guiScale().get();

        this.extraDummyFrames = Flashback.getConfig().exporting.exportRenderDummyFrames;

        try {
            if (tempFileInfo != null) {
                Files.createDirectories(tempFileInfo.folder);
            }

            int resolutionX = this.settings.resolutionX();
            int resolutionY = this.settings.resolutionY();

            if (this.settings.projection() == ExportProjection.CUBE_MAP || this.settings.projection() == ExportProjection.EQUIRECTANGULAR) {
                if (this.settings.projection() == ExportProjection.CUBE_MAP) {
                    resolutionX = (resolutionX + 3)/4;
                    resolutionY = (resolutionY + 2)/3;
                }

                var camera = Minecraft.getInstance().gameRenderer.mainCamera();
                camera.enablePanoramicMode();
            }

            try (VideoWriter encoder = createVideoWriter(this.settings, tempFileInfo);
                 SaveableFramebufferQueue downloader = new SaveableFramebufferQueue(resolutionX, resolutionY)) {
                doExport(encoder, downloader);
            }

            Path outputLocation = this.settings.output();
            boolean errorMovingToOutput = false;
            if (tempFileInfo != null) {
                try {
                    Files.move(tempFileInfo.file, this.settings.output(), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    Flashback.LOGGER.error("Error while moving temp file to export output", e);
                    outputLocation = tempFileInfo.file;
                    errorMovingToOutput = true;
                    keepTempFile = true;
                }
            }

            try {
                long size = 0;
                double duration = this.writtenFrames / this.settings.framerate();

                if (this.settings.container() != VideoContainer.PNG_SEQUENCE && Files.exists(outputLocation) && Files.isRegularFile(outputLocation)) {
                    size = Files.size(outputLocation);
                }

                ExportDoneWindow.addFinishedExportEntry(new ExportDoneWindow.FinishedExportEntry(this.settings, outputLocation, errorMovingToOutput, this.firstFrame, duration, size));
                this.firstFrame = null;
            } catch (IOException ignored) {}
        } catch (ReplayEndedException e) {
            // Nothing of the film is kept, and the exports that were to follow have no replay either
            Flashback.LOGGER.error("Export failed, no file was made: {}", this.settings.output(), e);
            ExportJobQueue.drainingQueue = false;
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            this.running = false;
            this.shouldChangeFramebufferSize = false;

            if (this.settings.projection() == ExportProjection.CUBE_MAP || this.settings.projection() == ExportProjection.EQUIRECTANGULAR) {
                Minecraft.getInstance().gameRenderer.mainCamera().disablePanoramicMode();
            }

            // Reset display size
            Minecraft.getInstance().options.guiScale().set(oldGuiScale);
            ((WindowExt)(Object)Minecraft.getInstance().getWindow()).flashback$updateScaledFramebuffer(true);

            // Refreeze server & client
            replayServer.replayPaused = true;
            ClientLevel level = Minecraft.getInstance().level;
            if (level != null) {
                level.tickRateManager().setFrozen(true);
            }

            Minecraft.getInstance().getSoundManager().stop();
            Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_CHIME, 1.0f));
            Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BELL, 1.0f));

            if (this.firstFrame != null) {
                this.firstFrame.close();
                this.firstFrame = null;
            }

            if (tempFileInfo != null) {
                if (!keepTempFile) {
                    try {
                        Files.deleteIfExists(tempFileInfo.file);
                    } catch (IOException ignored) {}
                }

                try {
                    Files.deleteIfExists(tempFileInfo.folder);
                } catch (IOException ignored) {}
            }
        }
    }

    private static VideoWriter createVideoWriter(ExportSettings settings, TempFileInfo tempFileInfo) {
        String filename;
        if (tempFileInfo != null) {
            filename = tempFileInfo.name;
        } else if (settings.pngSequenceFormat() != null) {
            String prefix;
            Path folder;

            if (Files.isDirectory(settings.output())) {
                prefix = "";
                folder = settings.output();
            } else {
                prefix = settings.output().getFileName().toString() + "-";
                folder = settings.output().getParent();
            }

            String formatter = prefix + settings.pngSequenceFormat();

            // Add extension if missing
            String extension = "." + settings.container().extension();
            if (!formatter.endsWith(extension)) {
                formatter = formatter + extension;
            }

            filename = folder.resolve(formatter).toString();
        } else {
            throw new IllegalStateException("settings.pngSequenceFormat() must not be null");
        }
        return new AsyncFFmpegVideoWriter(settings, filename);
    }

    private void doExport(VideoWriter videoWriter, SaveableFramebufferQueue downloader) {
        ReplayServer replayServer = Flashback.getReplayServer();
        if (replayServer == null) {
            return;
        }

        Minecraft mc = Minecraft.getInstance();

        Random random = new Random(1000);
        Random mathRandom = this.settings.resetRng() ? Utils.getInternalMathRandom() : null;

        this.setup(replayServer);
        this.updateRandoms(random, mathRandom);

        shouldChangeFramebufferSize = true;
        // Double gui scale if using SSAA which doubles resolution
        if (this.settings.ssaa()) {
            mc.options.guiScale().set(mc.options.guiScale().get() * 2);
        }
        ((WindowExt)(Object)Minecraft.getInstance().getWindow()).flashback$updateScaledFramebuffer(true);

        // What is trimmed away from the recordings of a project is not in the film
        com.moulberry.flashback.project.TimelineCuts cuts = replayServer.getCuts();
        List<TickInfo> ticks = withoutCuts(calculateTicks(this.settings.editorState(), this.settings.startTick(), this.settings.endTick(),
            this.settings.framerate()), this.settings.startTick(), cuts);
        // Where the pieces of the film were moved apart there is nothing: black frames, and silence
        if (!this.settings.depthMap()) {
            ticks = withGaps(ticks, this.settings.startTick(), replayServer.getGaps(), cuts.skip(0), this.settings.framerate());
        }
        boolean warmedUp = false;
        int lastTargetServerTick = -1;

        int clientTickCount = 0;

        this.renderStartTime = System.currentTimeMillis();

        double lastClientTickDouble = 0;
        int lastSegment = replayServer.getSegmentShownAt(this.settings.startTick());

        for (int tickIndex = 0; tickIndex < ticks.size(); tickIndex++) {
            TickInfo tickInfo = ticks.get(tickIndex);
            boolean frozen = tickInfo.frozen;
            this.currentTickDouble = tickInfo.serverTick;

            if (tickInfo.black) {
                // Empty room between two pieces of the film: the replay stands still, the frame is black and silent
                RenderTarget blackTarget = mc.gameRenderer.mainRenderTarget();
                boolean cube = this.settings.projection() == ExportProjection.CUBE_MAP || this.settings.projection() == ExportProjection.EQUIRECTANGULAR;
                for (int i = 0; i < (cube ? 6 : 1); i++) {
                    SaveableFramebuffer saveable = downloader.take();
                    FramebufferUtils.clear(blackTarget, BLACK_CLEAR_COLOUR);
                    FloatBuffer audioBuffer = null;
                    if (this.settings.recordAudio() && i == 0) {
                        audioSamples += 48000 / this.settings.framerate();
                        int renderSamples = (int) audioSamples;
                        audioSamples -= renderSamples;
                        int channels = this.settings.stereoAudio() ? 2 : 1;
                        // Zeroes: nothing is asked from the sound engine, so what was sounding goes on after the gap
                        audioBuffer = ByteBuffer.allocateDirect(renderSamples * 4 * channels).order(ByteOrder.nativeOrder()).asFloatBuffer();
                    }
                    saveable.audioBuffer = audioBuffer;
                    downloader.startDownload(blackTarget, saveable, this.settings.ssaa());
                }
                submitDownloadedFrames(videoWriter, downloader, false);
                this.shouldChangeFramebufferSize = false;
                boolean cancelBlack = finishFrameNormal(blackTarget, tickIndex, ticks.size());
                this.shouldChangeFramebufferSize = true;
                if (cancelBlack) {
                    ExportJobQueue.drainingQueue = false;
                    break;
                }
                continue;
            }
            boolean warmUp = !warmedUp;
            warmedUp = true;
            int targetServerTick = this.settings.startTick() + (int) currentTickDouble;

            float deltaTicksFloat = (float)(tickInfo.clientTick - lastClientTickDouble);
            lastClientTickDouble = tickInfo.clientTick;
            double partialClientTick = tickInfo.clientTick - (int) tickInfo.clientTick;

            // Wait until server is on correct replay tick
            long start = System.nanoTime();
            // The film can also start with a part that is trimmed away
            boolean overCut = warmUp ? targetServerTick != this.settings.startTick() : cuts.between(lastTargetServerTick, targetServerTick);
            lastTargetServerTick = targetServerTick;
            if (overCut) {
                replayServer.quietJump = true;
            }
            this.setServerTickAndWait(replayServer, targetServerTick, false);
            serverTickTimeNanos += System.nanoTime() - start;

            // Tick client
            while (clientTickCount < (int) tickInfo.clientTick) {
                start = System.nanoTime();
                this.updateRandoms(random, mathRandom);
                this.runClientTick(frozen);
                clientTickTimeNanos += System.nanoTime() - start;

                clientTickCount += 1;
            }

            // The next recording of a project starts: everything in it has to be there from its first frame
            boolean segmentChanged = false;
            long settleStart = System.nanoTime();
            int segment = replayServer.getSegmentShownAt(targetServerTick);
            if (segment != lastSegment || overCut) {
                // The same after a part that is trimmed away: nobody may be seen sliding to where they are now
                lastSegment = segment;
                segmentChanged = true;
                this.waitForNextSegment(replayServer, targetServerTick, frozen);
            }
            settleStart = System.nanoTime() - settleStart;

            this.updateClientFreeze(frozen);

            DeltaTracker.Timer timer = mc.deltaTracker;
            timer.updateFrozenState(frozen);
            timer.updatePauseState(false);
            timer.deltaTicks = deltaTicksFloat;
            timer.realtimeDeltaTicks = deltaTicksFloat;
            timer.deltaTickResidual = (float) partialClientTick;
            timer.pausedDeltaTickResidual = (float) partialClientTick;

            AccurateEntityPositionHandler.apply(mc.level, timer);

            // Apply keyframes
            if (frozen) {
                FlashbackAudioManager.pauseAll();
            } else {
                FlashbackAudioManager.startHandling();
            }
            try {
                com.moulberry.flashback.visuals.SpectateCamera.setHiddenInMainView(null);
                KeyframeHandler keyframeHandler = new MinecraftKeyframeHandler(mc);
                this.settings.editorState().applyKeyframes(keyframeHandler, (float)(this.settings.startTick() + currentTickDouble));
            } finally {
                if (!frozen) {
                    FlashbackAudioManager.finishHandling();
                }
            }

            settleStart = System.nanoTime() - settleStart;
            long pauseScreenStart = System.currentTimeMillis();
            int additionalDummyFrames = this.extraDummyFrames;
            if (warmUp) {
                additionalDummyFrames = Math.max(this.extraDummyFrames, 60);
            } else if (segmentChanged) {
                additionalDummyFrames = Math.max(this.extraDummyFrames, 20);
            }
            int lastVisibleSections = -1;
            boolean settleAgain = false, settledAgain = false;
            while (mc.gui.overlay() != null || mc.gui.screen() != null || additionalDummyFrames > 0 || this.waitsForPacks(warmUp, pauseScreenStart)) {
                boolean overlayOrScreen = mc.gui.overlay() != null || mc.gui.screen() != null || this.waitsForPacks(warmUp, pauseScreenStart);
                if (overlayOrScreen) {
                    replayServer.tickRightAway = true;
                    this.runClientTick(frozen);
                    if ((segmentChanged || warmUp) && !settledAgain) {
                        // The game is being set up for another recording and puts the camera into the character when it is done
                        settleAgain = true;
                        additionalDummyFrames = Math.max(additionalDummyFrames, 20);
                    }
                }
                if (additionalDummyFrames > 0) {
                    additionalDummyFrames -= 1;
                }
                if (segmentChanged && System.currentTimeMillis() - pauseScreenStart < 10000) {
                    // Terrain is built in the background. Done when nothing changes for a number of frames
                    if (!FilmTerrain.isComplete()) {
                        LockSupport.parkNanos("waiting for terrain", 5_000_000L);
                    }
                    int visibleSections = mc.levelRenderer.visibleSections().size();
                    if (visibleSections != lastVisibleSections || !mc.levelRenderer.hasRenderedAllSections()) {
                        lastVisibleSections = visibleSections;
                        additionalDummyFrames = Math.max(additionalDummyFrames, 20);
                    }
                    // Nothing at all to see: the chunks are still on their way, and only a client tick takes them in.
                    // A camera that really looks at an empty sky gives up after 3 seconds
                    if (visibleSections == 0 && !settledAgain && System.currentTimeMillis() - pauseScreenStart < 3000) {
                        this.runClientTick(frozen);
                        settleAgain = true;
                        additionalDummyFrames = Math.max(additionalDummyFrames, 20);
                    }
                }

                RenderTarget renderTarget = mc.gameRenderer.mainRenderTarget();
                render(renderTarget, mc.deltaTracker);

                if (overlayOrScreen) {
                    finishFrame(renderTarget, new ArrayList<>(List.of("Waiting for overlay to disappear")), true, false);
                } else if (warmUp) {
                    finishFrame(renderTarget, new ArrayList<>(List.of("Warming up... " + Math.max(0, 60 - additionalDummyFrames) + "/60")), true, false);
                } else {
                    finishHiddenFrame();
                }

                if (overlayOrScreen) {
                    LockSupport.parkNanos("waiting for pause overlay to disappear", segmentChanged ? 10_000_000L : 50_000_000L);

                    // Force remove screens/overlays after 5s/15s respectively
                    long currentTime = System.currentTimeMillis();
                    if (pauseScreenStart > currentTime) {
                        pauseScreenStart = currentTime;
                    }
                    if (currentTime - pauseScreenStart > 5000 && mc.gui.screen() != null) {
                        mc.gui.setScreen(null);
                    }
                    // Packs that are taken away while they load would never be done, and no other could be loaded after them
                    if (currentTime - pauseScreenStart > (mc.gui.overlay() instanceof LoadingOverlay ? 180_000 : 15_000)) {
                        mc.gui.setOverlay(null);
                    }
                }

                this.updateClientFreeze(frozen);

                timer.updateFrozenState(frozen);
                timer.updatePauseState(false);
                timer.deltaTicks = deltaTicksFloat;
                timer.realtimeDeltaTicks = deltaTicksFloat;
                timer.deltaTickResidual = (float) partialClientTick;
                timer.pausedDeltaTickResidual = (float) partialClientTick;

                if (settleAgain && !settledAgain && additionalDummyFrames <= 1 && mc.gui.overlay() == null && mc.gui.screen() == null) {
                    // The terrain is here now, so are the entities in it: put them and the camera where they belong
                    settledAgain = true;
                    additionalDummyFrames = 20;
                    if (segmentChanged) {
                        this.waitForNextSegment(replayServer, targetServerTick, frozen);
                    }
                    AccurateEntityPositionHandler.apply(mc.level, timer);
                    this.settings.editorState().applyKeyframes(new MinecraftKeyframeHandler(mc), (float)(this.settings.startTick() + currentTickDouble));
                }
            }

            settleTimeNanos += System.nanoTime() - settleStart;
            settledCuts += segmentChanged ? 1 : 0;

            RenderTarget renderTarget = Minecraft.getInstance().gameRenderer.mainRenderTarget();

            ExportProjection projection = this.settings.projection();

            if (projection == ExportProjection.CUBE_MAP || projection == ExportProjection.EQUIRECTANGULAR) {
                var player = mc.player;

                for (int i = 0; i < 6; i++) {
                    if (i < 4) {
                        player.setYRot(90.0f * i - 90.0f);
                        player.setXRot(0.0f);
                    } else if (i == 4) {
                        player.setYRot(0.0f);
                        player.setXRot(-90.0f);
                    } else if (i == 5) {
                        player.setYRot(0.0f);
                        player.setXRot(90.0f);
                    }
                    player.setOldRot();

                    SaveableFramebuffer saveable = downloader.take();
                    if (this.settings.depthMap()) {
                        this.saveDepthAfterLevel = () -> {
                            downloader.startDepthDownload(renderTarget, saveable);
                        };
                    }

                    // Perform rendering
                    PerfectFrames.waitUntilFrameReady();
                    start = System.nanoTime();
                    render(renderTarget, timer);
                    finishHiddenFrame();
                    if (PerfectFrames.isMissingHeadSkins()) {
                        // Heads that came into view just now: once more, with their own faces
                        PerfectFrames.waitUntilFrameReady();
                        render(renderTarget, timer);
                        finishHiddenFrame();
                    }
                    renderTimeNanos += System.nanoTime() - start;

                    // Capture audio if necessary
                    FloatBuffer audioBuffer = null;
                    if (this.settings.recordAudio() && i == 0) {
                        long device = Minecraft.getInstance().getSoundManager().soundEngine.library.currentDevice;

                        audioSamples += 48000 / this.settings.framerate();
                        int renderSamples = (int) audioSamples;
                        audioSamples -= renderSamples;

                        int channels = this.settings.stereoAudio() ? 2 : 1;

                        audioBuffer = ByteBuffer.allocateDirect(renderSamples * 4 * channels).order(ByteOrder.nativeOrder()).asFloatBuffer();
                        SOFTLoopback.alcRenderSamplesSOFT(device, audioBuffer, renderSamples);
                    }
                    saveable.audioBuffer = audioBuffer;

                    if (this.settings.depthMap()) {
                        this.tryDepthDownload();
                    } else {
                        downloader.startDownload(renderTarget, saveable, this.settings.ssaa());
                    }
                }
            } else {
                SaveableFramebuffer saveable = downloader.take();
                if (this.settings.depthMap()) {
                    this.saveDepthAfterLevel = () -> {
                        downloader.startDepthDownload(renderTarget, saveable);
                    };
                }

                // Perform rendering
                PerfectFrames.waitUntilFrameReady();
                start = System.nanoTime();
                render(renderTarget, timer);
                finishHiddenFrame();
                if (PerfectFrames.isMissingHeadSkins()) {
                    // Heads that came into view just now: once more, with their own faces
                    PerfectFrames.waitUntilFrameReady();
                    render(renderTarget, timer);
                    finishHiddenFrame();
                }
                renderTimeNanos += System.nanoTime() - start;

                // Capture audio if necessary
                FloatBuffer audioBuffer = null;
                if (this.settings.recordAudio()) {
                    long device = Minecraft.getInstance().getSoundManager().soundEngine.library.currentDevice;

                    audioSamples += 48000 / this.settings.framerate();
                    int renderSamples = (int) audioSamples;
                    audioSamples -= renderSamples;

                    int channels = this.settings.stereoAudio() ? 2 : 1;

                    audioBuffer = ByteBuffer.allocateDirect(renderSamples * 4 * channels).order(ByteOrder.nativeOrder()).asFloatBuffer();
                    SOFTLoopback.alcRenderSamplesSOFT(device, audioBuffer, renderSamples);
                }
                saveable.audioBuffer = audioBuffer;

                if (this.settings.depthMap()) {
                    this.tryDepthDownload();
                } else {
                    downloader.startDownload(renderTarget, saveable, this.settings.ssaa());
                }
            }

            submitDownloadedFrames(videoWriter, downloader, false);

            this.shouldChangeFramebufferSize = false;
            boolean cancel = finishFrameNormal(renderTarget, tickIndex, ticks.size());
            this.shouldChangeFramebufferSize = true;

            if (cancel) {
                ExportJobQueue.drainingQueue = false;
                break;
            }
        }

        submitDownloadedFrames(videoWriter, downloader, true);

        long finishStart = System.currentTimeMillis();
        videoWriter.finish(info -> {
            long time = System.currentTimeMillis() - finishStart;
            String progress = "Finalizing video (" + info + ")... " + time/1000 + "s";
            finishFrameFinal(Minecraft.getInstance().gameRenderer.mainRenderTarget(), progress, false);
        });

        Flashback.LOGGER.info("Exported {} frames in {} ms: server {}, client {}, {} cuts {}, render {}, encode {}, finishing {} ms",
            this.writtenFrames, System.currentTimeMillis() - this.renderStartTime, serverTickTimeNanos / 1_000_000, clientTickTimeNanos / 1_000_000,
            this.settledCuts, this.settleTimeNanos / 1_000_000, renderTimeNanos / 1_000_000, encodeTimeNanos / 1_000_000,
            System.currentTimeMillis() - finishStart);
    }

    public void tryDepthDownload() {
        if (this.saveDepthAfterLevel != null) {
            this.saveDepthAfterLevel.run();
            this.saveDepthAfterLevel = null;
        }
    }

    private static void render(RenderTarget renderTarget, DeltaTracker.Timer timer) {
        Minecraft minecraft = Minecraft.getInstance();

        if (minecraft.level != null) {
            minecraft.level.update();
        }
        minecraft.gameRenderer.update(timer);
        minecraft.gameRenderer.extract(timer, true);
        RenderSystem.executePendingTasks();

        FramebufferUtils.clear(renderTarget, EMPTY_CLEAR_COLOUR);
        minecraft.gameRenderer.render(timer, true);
    }

    private void updateRandoms(Random random, Random mathRandom) {
        if (!this.settings.resetRng()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();

        long connectionSeed = random.nextLong();
        long levelSeed = random.nextLong();
        long entitySeed = random.nextLong();
        long mathSeed = random.nextLong();
        long particleSeed = random.nextLong();
        this.currentClientTickSeed = random.nextLong();
        this.currentInitialEntityTickSeed = random.nextLong();

        if (minecraft.getConnection() != null) {
            minecraft.getConnection().random.setSeed(connectionSeed);
        }
        if (minecraft.level != null) {
            minecraft.level.random.setSeed(levelSeed);

            for (Entity entity : minecraft.level.entitiesForRendering()) {
                if (entity == null) {
                    continue;
                }

                entity.getRandom().setSeed(entitySeed ^ entity.getUUID().getMostSignificantBits());
            }
        }
        if (mathRandom != null) {
            mathRandom.setSeed(mathSeed);
        }
        this.particleRandom.setSeed(particleSeed);
    }

    private void setup(ReplayServer replayServer) {
        Minecraft minecraft = Minecraft.getInstance();

        replayServer.setDesiredTickRate(20.0f, true);

        if (replayServer.getReplayTick() != this.settings.startTick()) {
            int currentTick = Math.max(0, this.settings.startTick() - 40);
            // Not from the recording before: the game would only be set up for this one while the film already starts
            var segments = replayServer.getSegments();
            if (segments.size() > 1) {
                int shown = replayServer.getSegmentShownAt(this.settings.startTick());
                if (shown > 0) {
                    currentTick = Math.max(currentTick, segments.get(shown).startTick() + 1);
                }
            }

            // Ensure replay server is paused at currentTick
            this.setServerTickAndWait(replayServer, currentTick, true);
            this.runClientTick(false);
            this.waitForWorld(replayServer, currentTick);

            // Clear particles
            minecraft.particleEngine.clearParticles();

            // Reset all walk animations & tick counts
            if (minecraft.level != null) {
                for (Entity entity : minecraft.level.entitiesForRendering()) {
                    if (entity instanceof LivingEntity livingEntity) {
                        livingEntity.walkAnimation.stop();
                    }
                    entity.tickCount = 0;
                }
            }

            // Advance until tick is at start
            while (currentTick < this.settings.startTick()) {
                currentTick += 1;
                this.setServerTickAndWait(replayServer, currentTick, true);
                this.runClientTick(false);
            }

            // Apply initial position and keyframes at start tick
            LocalPlayer player = minecraft.player;
            if (player != null) {
                Vec3 position = this.settings.initialCameraPosition();
                player.snapTo(position.x, position.y, position.z, this.settings.initialCameraYaw(), this.settings.initialCameraPitch());
                player.getInterpolation().cancel();
                player.setDeltaMovement(Vec3.ZERO);
            }
            this.settings.editorState().applyKeyframes(new MinecraftKeyframeHandler(Minecraft.getInstance()), this.settings.startTick());
            this.runClientTick(false);

            // Ensured replay server is paused at startTick
            this.setServerTickAndWait(replayServer, this.settings.startTick(), true);
            this.runClientTick(false);
        } else {
            // Already there, but perhaps standing still for a while: the characters take up their step again
            this.setServerTickAndWait(replayServer, this.settings.startTick(), true);
            this.runClientTick(false);
        }

        // Remove screen
        minecraft.gui.setScreen(null);
    }

    /**
     * The film may start in another recording than the one that was just open. The game is set up for it first: what
     * happens meanwhile would pass it by, and the characters would start the film in the wrong pose.
     */
    private void waitForWorld(ReplayServer replayServer, int tick) {
        if (!replayServer.areViewersAway()) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        long until = System.nanoTime() + 20_000_000_000L;
        while (System.nanoTime() < until && (replayServer.areViewersAway() || minecraft.level == null || minecraft.player == null
                || minecraft.gui.screen() instanceof ServerReconfigScreen)) {
            replayServer.tickRightAway = true;
            this.runClientTick(false);
            LockSupport.parkNanos("waiting for the world of the first recording", 1_000_000L);
        }
        for (int i = 0; i < 3; i++) {
            this.setServerTickAndWait(replayServer, tick, true);
            this.runClientTick(false);
        }
    }

    /** The film doesn't start before the packs of the servers are there, but not for ever: one may be stuck. */
    private boolean waitsForPacks(boolean warmUp, long since) {
        return warmUp && System.currentTimeMillis() - since < 60_000 && com.moulberry.flashback.packs.ReplayPacks.isLoading();
    }

    private int waitingAtTick = -1;

    /**
     * Whether this lightning bolt has to wait: it only shines for a few ticks, and those spent on getting the first
     * frame after a cut ready are not in the film.
     */
    public boolean holdsLightning(net.minecraft.world.entity.LightningBolt bolt) {
        ReplayServer replayServer = Flashback.getReplayServer();
        return this.waitingAtTick >= 0 && replayServer != null && bolt.tickCount > replayServer.lightningAge(bolt.getId(), this.waitingAtTick);
    }

    /** Lets the camera arrive where it looks from in the next recording and the terrain and entities there load. */
    private void waitForNextSegment(ReplayServer replayServer, int tick, boolean frozen) {
        this.waitingAtTick = tick;
        try {
            this.waitForNextSegmentHoldingLightning(replayServer, tick, frozen);
        } finally {
            this.waitingAtTick = -1;
        }
    }

    private void waitForNextSegmentHoldingLightning(ReplayServer replayServer, int tick, boolean frozen) {
        Minecraft minecraft = Minecraft.getInstance();
        for (int i = 0; i < 10; i++) {
            this.settings.editorState().applyKeyframes(new MinecraftKeyframeHandler(minecraft), (float)(this.settings.startTick() + this.currentTickDouble));
            this.runClientTick(frozen);
            this.setServerTickAndWait(replayServer, tick, true);
        }
        this.runClientTick(frozen);
        minecraft.particleEngine.clearParticles();
    }

    private void setServerTickAndWait(ReplayServer replayServer, int targetTick, boolean force) {
        if (force || replayServer.getReplayTick() != targetTick) {
            this.finishedServerTick.set(false);

            replayServer.jumpToTick = targetTick;
            replayServer.replayPaused = true;
            replayServer.sendFinishedServerTick.set(true);
            this.waitingForServer = Thread.currentThread();
            LockSupport.unpark(replayServer.getRunningThread());

            while (!this.finishedServerTick.compareAndExchange(true, false)) {
                checkReplayGoesOn(replayServer, targetTick);
                LockSupport.parkNanos("waiting for server thread", 100000L);
            }
        }
    }

    /** After a crash of the server it only counts as stopped, the game reports the crash once the export is out of the way. */
    private static void checkReplayGoesOn(ReplayServer replayServer, int tick) {
        if (replayServer == null || !replayServer.isRunning() || replayServer.isStopped()) {
            throw new ReplayEndedException(tick);
        }
    }

    private void runClientTick(boolean frozen) {
        this.updateClientFreeze(frozen);

        Minecraft minecraft = Minecraft.getInstance();

        minecraft.packetProcessor().processQueuedPackets();
        minecraft.runAllTasks();
        this.updateClientFreeze(frozen);
        if (!frozen) {
            minecraft.getTextureManager().tick();
        }
        minecraft.tick();
        this.updateSoundSource(minecraft);

        this.updateClientFreeze(frozen);
        checkReplayGoesOn(Flashback.getReplayServer(), this.settings.startTick() + (int) this.currentTickDouble);
    }

    private void updateSoundSource(Minecraft minecraft) {
        EditorState editorState = this.settings.editorState();
        if (editorState != null) {
            Camera audioCamera = editorState.getAudioCamera();
            if (audioCamera != null) {
                minecraft.getSoundManager().updateSource(audioCamera);
                return;
            }
        }

        minecraft.getSoundManager().updateSource(Minecraft.getInstance().gameRenderer.mainCamera());
    }

    private void updateClientFreeze(boolean frozen) {
        ClientLevel level = Minecraft.getInstance().level;
        if (level != null) {
            level.tickRateManager().setFrozen(frozen);
        }
    }

    private void submitDownloadedFrames(VideoWriter videoWriter, SaveableFramebufferQueue downloader, boolean drain) {
        long start = System.currentTimeMillis();
        boolean firstDrainFrame = true;
        while (true) {
            if (drain) {
                long time = System.currentTimeMillis() - start;
                String progress = "Capturing " + downloader.pendingCount() + " output frames... " + time/1000 + "s";
                finishFrameFinal(Minecraft.getInstance().gameRenderer.mainRenderTarget(), progress, firstDrainFrame);
                firstDrainFrame = false;
            } else {
                RenderSystem.executePendingTasks();
            }

            if (this.settings.projection() == ExportProjection.CUBE_MAP || this.settings.projection() == ExportProjection.EQUIRECTANGULAR) {
                var frames = downloader.finishDownloadMultiple(6);

                if (frames == null) {
                    if (drain && !downloader.isEmpty()) {
                        LockSupport.parkNanos("waiting for frame to download", 100000L);
                        continue;
                    } else {
                        break;
                    }
                }

                if (!this.settings.transparent()) {
                    for (ImageFrame frame : frames) {
                        frame.makeOpaque();
                    }
                }

                int resolutionX = this.settings.resolutionX();
                int resolutionY = this.settings.resolutionY();

                ImageFrame target = new ImageFrame(resolutionX, resolutionY, frames[0].format, true);
                target.audioBuffer = frames[0].audioBuffer;

                if (this.settings.projection() == ExportProjection.CUBE_MAP) {
                    for (int i = 0; i < frames.length; i++) {
                        int positionX;
                        int positionY;

                        if (i < 4) {
                            positionX = resolutionX * i / 4;
                            positionY = resolutionY / 3;
                        } else if (i == 4) {
                            positionX = resolutionX / 4;
                            positionY = 0;
                        } else if (i == 5) {
                            positionX = resolutionX / 4;
                            positionY = resolutionY * 2 / 3;
                        } else {
                            break;
                        }

                        ImageFrame image = frames[i];
                        int sizeX = Math.min(image.width, target.width - positionX);
                        int sizeY = Math.min(image.height, target.height - positionY);
                        image.copyRect(target, 0, 0, positionX, positionY, sizeX, sizeY);
                    }
                } else {
                    for (int y = 0; y < resolutionY; y++) {
                        for (int x = 0; x < resolutionX; x++) {
                            double yaw = (double) x / resolutionX * 2.0 * Math.PI;
                            double pitch = (double) y / resolutionY * Math.PI - Math.PI/2.0;

                            // Sphere xyz
                            double sx = -Math.sin(yaw) * Math.cos(pitch);
                            double sy = Math.sin(pitch);
                            double sz = -Math.cos(yaw) * Math.cos(pitch);

                            // Cube xyz
                            double a = Math.max(Math.abs(sx), Math.max(Math.abs(sy), Math.abs(sz)));
                            double cx = sx / a;
                            double cy = sy / a;
                            double cz = sz / a;

                            if (cy == -1.0) {
                                ImageFrame image = frames[4];
                                int imageX = (int) Math.round((cx+1)/2 * (image.width-1));
                                int imageY = (int) Math.round((cz+1)/2 * (image.height-1));

                                image.copyPixel(target, imageX, imageY, x, y);
                            } else if (cy == 1.0) {
                                ImageFrame image = frames[5];
                                int imageX = (int) Math.round((cx+1)/2 * (image.width-1));
                                int imageY = image.height-1 - (int) Math.round((cz+1)/2 * (image.height-1));

                                image.copyPixel(target, imageX, imageY, x, y);
                            } else if (cz == -1.0) {
                                ImageFrame image = frames[3];
                                int imageX = image.width-1 - (int) Math.round((cx+1)/2 * (image.width-1));
                                int imageY = (int) Math.round((cy+1)/2 * (image.height-1));

                                image.copyPixel(target, imageX, imageY, x, y);
                            } else if (cz == 1.0) {
                                ImageFrame image = frames[1];
                                int imageX = (int) Math.round((cx+1)/2 * (image.width-1));
                                int imageY = (int) Math.round((cy+1)/2 * (image.height-1));

                                image.copyPixel(target, imageX, imageY, x, y);
                            } else if (cx == 1.0) {
                                ImageFrame image = frames[2];
                                int imageX = image.width-1 - (int) Math.round((cz+1)/2 * (image.width-1));
                                int imageY = (int) Math.round((cy+1)/2 * (image.height-1));

                                image.copyPixel(target, imageX, imageY, x, y);
                            } else if (cx == -1.0) {
                                ImageFrame image = frames[0];
                                int imageX = (int) Math.round((cz+1)/2 * (image.width-1));
                                int imageY = (int) Math.round((cy+1)/2 * (image.height-1));

                                image.copyPixel(target, imageX, imageY, x, y);
                            }
                        }
                    }
                }

                for (ImageFrame frame : frames) {
                    frame.close();
                }

                if (this.firstFrame == null) {
                    this.firstFrame = target.toOpaqueRgbaU8NativeImage();
                }
                this.writtenFrames += 1;

                long encodeStart = System.nanoTime();
                videoWriter.encode(target);
                encodeTimeNanos += System.nanoTime() - encodeStart;
            } else {
                ImageFrame frame = downloader.finishDownload();

                if (frame == null) {
                    if (drain && !downloader.isEmpty()) {
                        LockSupport.parkNanos("waiting for frame to download", 100000L);
                        continue;
                    } else {
                        break;
                    }
                }

                if (!this.settings.transparent()) {
                    frame.makeOpaque();
                }

                if (this.firstFrame == null) {
                    this.firstFrame = frame.toOpaqueRgbaU8NativeImage();
                }
                this.writtenFrames += 1;

                long encodeStart = System.nanoTime();
                videoWriter.encode(frame);
                encodeTimeNanos += System.nanoTime() - encodeStart;
            }
        }
    }

    private static ProjectionMatrixBuffer projectionBuffers = null;
    private static Projection projection;

    private static RenderTarget displayTarget = null;

    private boolean finishFrameNormal(RenderTarget framebuffer, int currentFrame, int totalFrames) {
        this.progressCount = currentFrame;
        this.progressOutOf = totalFrames;

        if (currentFrame == totalFrames) {
            this.finishFrameFinal(framebuffer, "Saving...", true);
            return false;
        }

        List<String> lines = new ArrayList<>();

        lines.add("Exported Frames: " + currentFrame + "/" + totalFrames);

        long currentTime = System.currentTimeMillis();
        long elapsed = currentTime - this.renderStartTime;
        lines.add("Time elapsed: " + formatTime(elapsed));

        if (currentFrame >= this.settings.framerate()) {
            long estimatedRemaining = (currentTime - this.renderStartTime) * (totalFrames - currentFrame) / currentFrame;
            lines.add("Estimated time remaining: " + formatTime(estimatedRemaining));
        } else {
            lines.add("Estimated time remaining: ~");
        }

        return this.finishFrame(framebuffer, lines, false, true);
    }

    private void finishFrameFinal(RenderTarget framebuffer, String customProgress, boolean forceShow) {
        List<String> lines = new ArrayList<>();
        lines.add(customProgress);
        this.finishFrame(framebuffer, lines, forceShow, false);
    }

    private static void finishHiddenFrame() {
        RenderSystem.executePendingTasks();
        RenderSystem.pollEvents();
        RenderSystem.getDevice().createCommandEncoder().submit();
        RenderSystem.getDynamicUniforms().reset();
        Minecraft.getInstance().levelRenderer.endFrame();
    }

    private boolean finishFrame(RenderTarget framebuffer, List<String> lines, boolean forceShow, boolean showCancel) {
        RenderSystem.executePendingTasks();
        RenderSystem.pollEvents();

        long currentTime = System.currentTimeMillis();
        if (currentTime - this.lastRenderMillis > 1000/60 || forceShow) {
            this.lastRenderMillis = currentTime;
        } else {
            RenderSystem.getDevice().createCommandEncoder().submit();
            RenderSystem.getDynamicUniforms().reset();
            Minecraft.getInstance().levelRenderer.endFrame();
            return false;
        }

        boolean cancel = false;

        Window window = Minecraft.getInstance().getWindow();

        Font font = Minecraft.getInstance().font;

        int windowFramebufferWidth = WindowSizeTracker.getWidth(window);
        int windowFramebufferHeight = WindowSizeTracker.getHeight(window);

        displayTarget = FramebufferUtils.resizeOrCreateFramebuffer(displayTarget, windowFramebufferWidth, windowFramebufferHeight, true);
        FramebufferUtils.clear(displayTarget, FramebufferUtils.BLACK_CLEAR_COLOUR);

        // Copy framebuffer to display
        float aspectWidth = framebuffer.width / (float) windowFramebufferWidth;
        float aspectHeight = framebuffer.height / (float) windowFramebufferHeight;
        float framebufferX1, framebufferY1, framebufferX2, framebufferY2;
        if (aspectWidth > aspectHeight) {
            framebufferX1 = 0;
            framebufferX2 = 1;
            framebufferY1 = 0.5f - aspectHeight/aspectWidth/2;
            framebufferY2 = 0.5f + aspectHeight/aspectWidth/2;
        } else {
            framebufferY1 = 0;
            framebufferY2 = 1;
            framebufferX1 = 0.5f - aspectWidth/aspectHeight/2;
            framebufferX2 = 0.5f + aspectWidth/aspectHeight/2;
        }
        FramebufferUtils.blitTo(framebuffer.getColorTextureView(), displayTarget, framebufferX1, framebufferY1, framebufferX2, framebufferY2);

        float guiScale = Math.min(windowFramebufferWidth / 420, windowFramebufferHeight / 240);
        int scaledWidth = (int) Math.ceil(windowFramebufferWidth / guiScale);
        int scaledHeight = (int) Math.ceil(windowFramebufferHeight / guiScale);

        if (projectionBuffers == null) {
            projectionBuffers = new ProjectionMatrixBuffer("flashback export");
            projection = new Projection();
            projection.setupOrtho(-1.0f, 1.0f, scaledWidth, scaledHeight, true);
        } else if (projection.width() != scaledWidth || projection.height() != scaledHeight) {
            projection.setSize(scaledWidth, scaledHeight);
        }

        var buffer = projectionBuffers.getBuffer(projection);
        RenderSystem.setProjectionMatrix(buffer, ProjectionType.ORTHOGRAPHIC);

        if (this.settings.name() != null) {
            lines.add(0, this.settings.name());
            lines.add(1, "");
        }

        lines.add("");

        boolean debugPressed = GLFW.glfwGetKey(Minecraft.getInstance().getWindow().handle(), GLFW.GLFW_KEY_F3) != GLFW.GLFW_RELEASE;
        if (pressedDebugKey != debugPressed) {
            pressedDebugKey = debugPressed;
            if (pressedDebugKey) {
                showingDebug = !showingDebug;
            }
        }

        if (showingDebug) {
            lines.add("ST: " + serverTickTimeNanos/1000000 + ", CT: " + clientTickTimeNanos/1000000);
            lines.add("RT: " + renderTimeNanos/1000000 + ", ET: " + encodeTimeNanos/1000000);
        } else {
            lines.add("Press [F3] to show debug info");
        }

        lines.add("");

        if (showCancel) {
            if (GLFW.glfwGetKey(Minecraft.getInstance().getWindow().handle(), GLFW.GLFW_KEY_ESCAPE) != GLFW.GLFW_RELEASE) {
                long current = System.currentTimeMillis();
                if (this.escapeCancelStartMillis <= 0 || current < this.escapeCancelStartMillis) {
                    this.escapeCancelStartMillis = current;
                }
                if (current - this.escapeCancelStartMillis > 3000) {
                    cancel = true;
                    lines.add("Saving...");
                } else {
                    long remainingSeconds = 3 - (current - this.escapeCancelStartMillis) / 1000;
                    lines.add("Hold [ESC] to cancel (" + remainingSeconds + "s)");
                }
            } else {
                lines.add("Hold [ESC] to cancel");
                this.escapeCancelStartMillis = -1;
            }
        }

        List<Font.PreparedText> preparedTexts = new ArrayList<>();

        int x = scaledWidth / 2;
        int y = scaledHeight / 2 - font.lineHeight * (lines.size() + 1)/2;
        for (String line : lines) {
            if (line.isEmpty()) {
                y += font.lineHeight / 2 + 1;
            } else {
                var prepared = font.prepareText(line, x - font.width(line)/2f, y, -1, true, 0);
                preparedTexts.add(prepared);
                y += font.lineHeight;
            }
        }

        double mouseX = ReplayUI.imguiGlfw.rawMouseX / window.getScreenWidth() * scaledWidth;
        double mouseY = ReplayUI.imguiGlfw.rawMouseY / window.getScreenHeight() * scaledHeight;

        y += font.lineHeight / 2 + 1;

        String patreon = "https://www.patreon.com/flashbackmod";
        int patreonWidth = font.width(patreon);
        if (mouseX > x - patreonWidth/2f && mouseX < x + patreonWidth/2f && mouseY > y && mouseY < y + font.lineHeight) {
            var underlined = Component.literal(patreon).withStyle(ChatFormatting.UNDERLINE);
            var prepared = font.prepareText(underlined.getVisualOrderText(), x - patreonWidth/2f, y, -1, true, false, 0);
            preparedTexts.add(prepared);

            if (GLFW.glfwGetMouseButton(window.handle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) != 0) {
                if (!this.patreonLinkClicked) {
                    this.patreonLinkClicked = true;
                    Util.getPlatform().openUri(patreon);
                }
            } else {
                this.patreonLinkClicked = false;
            }
        } else {
            var prepared = font.prepareText(patreon, x - patreonWidth/2f, y, -1, true, 0);
            preparedTexts.add(prepared);
            this.patreonLinkClicked = false;
        }

        LinkedHashMap<RenderType, List<TextRenderable>> textRenderablesForType = new LinkedHashMap<>();

        for (Font.PreparedText preparedText : preparedTexts) {
            preparedText.visit(new Font.GlyphVisitor() {
                @Override
                public void acceptRenderable(TextRenderable renderable) {
                    var renderType = renderable.renderType(Font.DisplayMode.POLYGON_OFFSET);
                    var renderables = textRenderablesForType.computeIfAbsent(renderType, k -> new ArrayList<>());
                    renderables.add(renderable);
                }
            });
        }

        try (ByteBufferBuilder byteBufferBuilder = new ByteBufferBuilder(1024)) {
            for (var entry : textRenderablesForType.entrySet()) {
                var renderType = entry.getKey();
                var renderables = entry.getValue();

                BufferBuilder bufferBuilder = new BufferBuilder(byteBufferBuilder, renderType.primitiveTopology(), renderType.format());

                var identity = new Matrix4f();
                for (var renderable : renderables) {
                    renderable.render(identity, bufferBuilder, LightCoordsUtil.FULL_BRIGHT, false);
                }

                MeshData meshData = bufferBuilder.build();

                if (meshData != null) {
                    try (FlashbackDrawBuffer drawBuffer = new FlashbackDrawBuffer(GpuBuffer.USAGE_MAP_WRITE)) {
                        drawBuffer.upload(meshData);
                        PreparedRenderType prepared = renderType.prepare();
                        PreparedRenderType withCustomTarget = new PreparedRenderType(prepared.pipeline(), new OutputTarget("Flashback Info", () -> displayTarget),
                            prepared.dynamicTransforms(), prepared.scissorState(), prepared.textures());
                        drawBuffer.drawRenderType(withCustomTarget);
                    }
                }
            }
        }

        if (!window.isMinimized()) {
            var windowSurface = Minecraft.getInstance().windowSurface();

            try {
                GpuSurface.Configuration config = new GpuSurface.Configuration(windowFramebufferWidth, windowFramebufferHeight, GpuSurface.PresentMode.FIFO);
                windowSurface.configure(config);
                windowSurface.acquireNextTexture();
            } catch (SurfaceException ignored) {}

            if (windowSurface.isAcquired()) {
                windowSurface.blitFromTexture(RenderSystem.getDevice().createCommandEncoder(), displayTarget.getColorTextureView());
            }

            RenderSystem.getDevice().createCommandEncoder().submit();

            if (windowSurface.isAcquired()) {
                windowSurface.present();
            }
        } else {
            RenderSystem.getDevice().createCommandEncoder().submit();
        }

        RenderSystem.getDynamicUniforms().reset();
        Minecraft.getInstance().levelRenderer.endFrame();

        return cancel;
    }

    private String formatTime(long millis) {
        long seconds = (millis / 1000) % 60;
        long minutes = (millis / 1000 / 60) % 60;
        long hours = millis / 1000 / 60 / 60;

        if (hours > 0) {
            return hours + "h " + minutes + "m " + seconds + "s";
        } else if (minutes > 0) {
            return minutes + "m " + seconds + "s";
        } else {
            return seconds + "s";
        }
    }

    private static final Vector4f BLACK_CLEAR_COLOUR = new Vector4f(0, 0, 0, 1);

    /** @param black nothing of the replay is shown: a black frame, for the empty room between two pieces of the film */
    private record TickInfo(double serverTick, double clientTick, boolean frozen, boolean black) {
        TickInfo(double serverTick, double clientTick, boolean frozen) {
            this(serverTick, clientTick, frozen, false);
        }
    }

    /**
     * Adds the black frames for the empty room between the pieces of the film. The room in front of a tick is in the
     * film when the film passes into that tick, and also when the film starts with it.
     */
    private static List<TickInfo> withGaps(List<TickInfo> ticks, int startTick, com.moulberry.flashback.project.TimelineGaps gaps,
            int firstPlayedTick, double fps) {
        if (gaps.isEmpty() || ticks.isEmpty()) {
            return ticks;
        }
        List<TickInfo> all = new ArrayList<>();
        int last = Integer.MIN_VALUE;
        double lastClientTick = 0;
        double frames = 0;
        for (TickInfo tick : ticks) {
            int serverTick = startTick + (int) tick.serverTick;
            int room;
            if (last == Integer.MIN_VALUE) {
                room = serverTick <= firstPlayedTick ? gaps.between(-1, serverTick) : 0;
            } else {
                room = serverTick > last ? gaps.between(last, serverTick) : 0;
            }
            if (room > 0) {
                frames += room / 20.0 * fps;
                int whole = (int) Math.round(frames);
                frames -= whole;
                for (int i = 0; i < whole; i++) {
                    all.add(new TickInfo(tick.serverTick, lastClientTick, tick.frozen, true));
                }
            }
            all.add(tick);
            last = serverTick;
            lastClientTick = tick.clientTick;
        }
        return all;
    }

    /**
     * The frames that are left when the trimmed parts are taken out; time on the client goes on as if they were never
     * there. Only whole ticks are taken out of it, exactly the ones that are cut. The client and the replay so begin
     * their ticks in the same frame: when they are a part of a tick apart, a tick of the client sometimes finds no new
     * tick of the replay and sometimes two, and everything that moves stands still and then leaps.
     */
    private static List<TickInfo> withoutCuts(List<TickInfo> ticks, int startTick, com.moulberry.flashback.project.TimelineCuts cuts) {
        if (cuts.isEmpty()) {
            return ticks;
        }
        List<TickInfo> kept = new ArrayList<>();
        double start = playedTicks(startTick, 0, cuts);
        for (TickInfo tick : ticks) {
            if (!cuts.contains(startTick + (int) tick.serverTick)) {
                kept.add(new TickInfo(tick.serverTick, playedTicks(startTick, tick.clientTick, cuts) - start, tick.frozen));
            }
        }
        return kept.isEmpty() ? ticks : kept;
    }

    /** How many ticks are played before this moment of the timeline. During a cut (a freeze can begin in one) none pass. */
    private static double playedTicks(int startTick, double tick, com.moulberry.flashback.project.TimelineCuts cuts) {
        int whole = (int) tick;
        int timelineTick = startTick + whole;
        double partial = cuts.contains(timelineTick) ? 0.0 : tick - whole;
        return timelineTick - cuts.cutTicks(timelineTick) + partial;
    }

    private static List<TickInfo> calculateTicks(EditorState editorState, int startTick, int endTick, double fps) {
        List<TickInfo> ticks = new ArrayList<>();

        ticks.add(new TickInfo(0, 0, false));

        BigDecimal lastResidual = BigDecimal.ZERO;
        BigDecimal residual = BigDecimal.ZERO;
        BigDecimal fpsReciprocal = BigDecimal.ONE.divide(BigDecimal.valueOf(fps), MathContext.DECIMAL128);
        int currentTick = 0;

        TickrateKeyframeCapture capture = new TickrateKeyframeCapture();

        int count = endTick - startTick;
        int startFrozen = -1;
        while (currentTick <= count) {
            BigDecimal remainingFrame = BigDecimal.ONE;

            while (remainingFrame.compareTo(BigDecimal.ZERO) > 0) {
                capture.tickrate = 20.0f;
                capture.frozen = false;
                editorState.applyKeyframes(capture, startTick + currentTick + residual.floatValue());

                capture.tickrate = Math.max(KeyframeChangeTickrate.MIN_TICKRATE, capture.tickrate);

                BigDecimal ticksThisFrame = BigDecimal.valueOf(capture.tickrate).multiply(fpsReciprocal).multiply(remainingFrame);
                if (ticksThisFrame.compareTo(BigDecimal.ONE) > 0) {
                    residual = residual.add(BigDecimal.ONE);
                    // remainingFrame *= 1 - 1/ticksThisFrame
                    BigDecimal lastRemainingFrame = remainingFrame;
                    remainingFrame = remainingFrame.multiply(BigDecimal.ONE.subtract(BigDecimal.ONE.divide(ticksThisFrame, MathContext.DECIMAL128))).round(MathContext.DECIMAL128);
                    if (remainingFrame.compareTo(lastRemainingFrame) >= 0) {
                        throw new IllegalStateException("remainingFrame >= lastRemainingFrame");
                    }
                } else {
                    residual = residual.add(ticksThisFrame);
                    break;
                }
            }

            int roundedResidual = residual.intValue();
            residual = residual.subtract(BigDecimal.valueOf(roundedResidual));
            currentTick += roundedResidual;

            if (currentTick >= count) {
                break;
            }

            double currentTickDouble = currentTick + residual.doubleValue();
            if (roundedResidual > 0 && currentTickDouble % 1.0 == 0.0) {
                residual = BigDecimal.ZERO;
            }

            // Sanity checks to make sure we don't get into an infinite loop
            if (roundedResidual < 0) {
                throw new IllegalStateException("roundedResidual < 0");
            } else if (roundedResidual == 0 && residual.compareTo(lastResidual) <= 0) {
                throw new IllegalStateException("roundedResidual == 0 && residual <= lastResidual)");
            }
            lastResidual = residual;

            if (!capture.frozen) {
                startFrozen = -1;
                ticks.add(new TickInfo(currentTickDouble, currentTickDouble, false));
            } else {
                if (startFrozen < 0) {
                    startFrozen = currentTick;
                }

                if (capture.frozenDelay == 0) {
                    ticks.add(new TickInfo(currentTickDouble, Math.min(currentTickDouble, startFrozen), true));
                    continue;
                }

                double deltaFromStart = currentTickDouble - startFrozen;
                double freezeClientTicks = capture.frozenDelay <= 5 ? 0.999 : 1.999;
                double freezeDerivative = capture.frozenDelay <= 5 ? 1.0 : 0.5;
                if (deltaFromStart > capture.frozenDelay) {
                    ticks.add(new TickInfo(currentTickDouble, Math.min(currentTickDouble, startFrozen + freezeClientTicks), true));
                } else if (capture.frozenDelay == 1) {
                    ticks.add(new TickInfo(currentTickDouble, Math.min(currentTickDouble, startFrozen + freezeClientTicks), false));
                } else {
                    double freezePowerBase = FreezeSlowdownFormula.getFreezePowerBase(capture.frozenDelay, freezeDerivative);
                    double clientTicks = freezeClientTicks * FreezeSlowdownFormula.calculateFreezeClientTick(deltaFromStart, capture.frozenDelay, freezePowerBase);
                    ticks.add(new TickInfo(currentTickDouble, Math.min(currentTickDouble, startFrozen + clientTicks), false));
                }
            }
        }

        return ticks;
    }


}
