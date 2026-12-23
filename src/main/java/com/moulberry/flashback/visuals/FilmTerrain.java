package com.moulberry.flashback.visuals;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.DualCamera;
import com.moulberry.flashback.ext.RenderSectionExt;
import com.moulberry.flashback.mixin.terrain.AccessorLevelExtractor;
import com.moulberry.flashback.mixin.terrain.AccessorLevelRenderer;
import com.moulberry.flashback.mixin.terrain.AccessorSectionOcclusionGraph;
import com.moulberry.flashback.mixin.terrain.AccessorViewArea;
import com.moulberry.flashback.playback.ReplayServer;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SectionUpdateTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SectionOcclusionGraph;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.ChunkLoadingRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * The terrain in the picture of the film, complete from the first frame of every shot.
 * <p>
 * The game looks for the visible parts of the world and builds them in the background, after a frame was drawn. For a
 * player who walks that is fine. A cut of the camera shows two or more frames without trees, houses or water, live and in
 * an exported video. Here the frame waits until everything in it is built.
 * <p>
 * The game also keeps one list of terrain, around one camera. With the free camera and the render camera drawn in turns,
 * each threw away what the other one needed. The render camera has a list of its own.
 */
public final class FilmTerrain {

    /** So many parts are built right here. More of them are faster in the background, on all cores. */
    private static final int BUILT_AT_ONCE = 3;
    private static final long LIVE_NANOS = 60_000_000L;
    private static final long EXPORT_NANOS = 10_000_000_000L;
    private static final long LIGHT_QUIET_NANOS = 300_000_000L;
    private static final long LIGHT_QUIET_ALL_THERE_NANOS = 60_000_000L;
    private static final long LIGHT_MAX_NANOS = 1_500_000_000L;

    private record View(ViewArea area, SectionOcclusionGraph graph, ObjectArrayList<SectionRenderDispatcher.RenderSection> visible,
                        ObjectArrayList<SectionRenderDispatcher.RenderSection> nearby, SectionUpdateTracker tracker,
                        BlockPos lastSort, int sortIndex, double rotX, double rotY) {
    }

    private static volatile View film = null;
    private static volatile View free = null;
    private static volatile SectionOcclusionGraph freeGraph = null;
    private static volatile ViewArea freeArea = null;
    private static ClientLevel level = null;
    private static boolean inFilm = false;
    private static boolean complete = true;
    private static boolean cut = false;

    private FilmTerrain() {
    }

    /** The camera of this frame jumped: a cut, perhaps to another recording. */
    public static void cut() {
        cut = true;
    }

    /**
     * The light of a recording reaches the client from the light thread of the server, a few hundred milliseconds
     * after the chunks it belongs to. Live that is a blink. In a video the first frames of the shot were drawn with the
     * light the client worked out itself, and then the terrain changed. The first frame after a cut takes in what
     * comes until nothing more comes for a while: a short one when the server has sent all it had and all of it is here.
     */
    private static void waitForLight(Minecraft minecraft) {
        ClientLevel startLevel = minecraft.level;
        long start = System.nanoTime();
        long lastLight = start;
        ReplayServer server = Flashback.getReplayServer();
        while (System.nanoTime() - start < LIGHT_MAX_NANOS && minecraft.level == startLevel) {
            int before = startLevel.lightUpdateQueue.size();
            minecraft.packetProcessor().processQueuedPackets();
            if (minecraft.level != startLevel) {
                return;
            }
            if (startLevel.lightUpdateQueue.size() > before) {
                lastLight = System.nanoTime();
            }
            while (!startLevel.lightUpdateQueue.isEmpty() && System.nanoTime() - start < LIGHT_MAX_NANOS) {
                startLevel.update();
            }
            long quiet = System.nanoTime() - lastLight;
            if (quiet > LIGHT_QUIET_ALL_THERE_NANOS && server != null && server.isLightThere()) {
                return;
            }
            if (quiet > LIGHT_QUIET_NANOS) {
                if (server != null && server.lightOnItsWay.get() <= 0) {
                    // What still seems to be missing got lost while the viewer changed worlds
                    server.forgetLostLight();
                }
                return;
            }
            LockSupport.parkNanos("waiting for the light of the recording", 2_000_000L);
        }
    }

    /** The client took in light. */
    public static void lightCame(ClientboundLightUpdatePacket packet) {
        ReplayServer server = Flashback.getReplayServer();
        if (server != null) {
            server.lightWasTakenIn(packet.getX(), packet.getZ());
        }
    }

    /** Whether everything in the last film frame was there. */
    public static boolean isComplete() {
        return complete;
    }

    /** Whether the client has the world at this place at all. */
    public static boolean isWorldThere(Minecraft minecraft, double x, double z) {
        return minecraft.level != null && minecraft.level.getChunkSource().hasChunk(Mth.floor(x) >> 4, Mth.floor(z) >> 4);
    }

    /** From here on the game works with the terrain of the render camera. False: not now, the game is about to start over. */
    public static boolean enter(Minecraft minecraft) {
        AccessorLevelRenderer renderer = (AccessorLevelRenderer) minecraft.levelRenderer;
        AccessorLevelExtractor extractor = (AccessorLevelExtractor) minecraft.levelExtractor;
        ViewArea area = renderer.flashback$getViewArea();
        int distance = minecraft.options.getEffectiveRenderDistance();
        if (area == null || minecraft.level == null || extractor.flashback$getTracker() == null
                || minecraft.levelRenderer.sectionRenderDispatcher() == null || extractor.flashback$shouldInvalidate()
                || extractor.flashback$shouldReset() || extractor.flashback$getLastViewDistance() != distance) {
            return false;
        }
        if (film == null || level != minecraft.level || freeArea != area) {
            dispose();
            AccessorSectionOcclusionGraph from = (AccessorSectionOcclusionGraph) minecraft.levelRenderer.sectionOcclusionGraph();
            SectionOcclusionGraph graph = new SectionOcclusionGraph();
            ViewArea filmArea = new ViewArea(minecraft.levelRenderer.sectionRenderDispatcher(), minecraft.level.getMinY(),
                minecraft.level.getMaxY(), minecraft.level.getMinSectionY(), minecraft.level.getMaxSectionY(), distance, graph);
            graph.waitAndReset(filmArea);
            ((AccessorSectionOcclusionGraph) graph).flashback$getLoadedChunks().addAll(from.flashback$getLoadedChunks());
            ((AccessorSectionOcclusionGraph) graph).flashback$getEmptySections().addAll(from.flashback$getEmptySections());
            level = minecraft.level;
            freeGraph = minecraft.levelRenderer.sectionOcclusionGraph();
            freeArea = area;
            film = new View(filmArea, graph, new ObjectArrayList<>(), new ObjectArrayList<>(),
                new SectionUpdateTracker(minecraft.level, distance), null, 0, Double.NaN, Double.NaN);
        }
        free = take(renderer, extractor);
        put(renderer, extractor, film);
        inFilm = true;
        return true;
    }

    public static void leave(Minecraft minecraft) {
        if (!inFilm) {
            return;
        }
        AccessorLevelRenderer renderer = (AccessorLevelRenderer) minecraft.levelRenderer;
        AccessorLevelExtractor extractor = (AccessorLevelExtractor) minecraft.levelExtractor;
        inFilm = false;
        film = take(renderer, extractor);
        put(renderer, extractor, free);
        free = null;
    }

    /** The game throws its terrain away, or another world begins. */
    public static void dispose() {
        View old = film;
        if (inFilm || old == null) {
            return;
        }
        film = null;
        freeGraph = null;
        freeArea = null;
        level = null;
        old.graph.waitAndReset(null);
        old.area.releaseAllBuffers();
    }

    private static View take(AccessorLevelRenderer renderer, AccessorLevelExtractor extractor) {
        return new View(renderer.flashback$getViewArea(), renderer.flashback$getGraph(), renderer.flashback$getVisible(),
            renderer.flashback$getNearby(), extractor.flashback$getTracker(), renderer.flashback$getLastSort(),
            renderer.flashback$getSortIndex(), extractor.flashback$getRotX(), extractor.flashback$getRotY());
    }

    private static void put(AccessorLevelRenderer renderer, AccessorLevelExtractor extractor, View view) {
        renderer.flashback$setViewArea(view.area);
        renderer.flashback$setGraph(view.graph);
        renderer.flashback$setVisible(view.visible);
        renderer.flashback$setNearby(view.nearby);
        renderer.flashback$setLastSort(view.lastSort);
        renderer.flashback$setSortIndex(view.sortIndex);
        extractor.flashback$setTracker(view.tracker);
        extractor.flashback$setRotX(view.rotX);
        extractor.flashback$setRotY(view.rotY);
    }

    /** A block changed: the terrain that is not in use now has to know too. */
    public static void changed(int x, int y, int z, boolean byPlayer) {
        View other = inFilm ? free : film;
        if (other != null) {
            other.tracker.setDirty(x, y, z, byPlayer);
        }
    }

    /** Chunks that came and went are told only once, so both have to hear it. */
    public static void chunksChanged(SectionOcclusionGraph graph, ChunkLoadingRenderState state) {
        View filmView = film;
        if (filmView == null) {
            return;
        }
        SectionOcclusionGraph other = graph == freeGraph ? filmView.graph : graph == filmView.graph ? freeGraph : null;
        if (other != null) {
            other.updateLoadedChunks(state.addedLoadedChunks, state.removedLoadedChunks);
            other.updateEmptySections(state.addedEmptySections, state.removedEmptySections);
        }
    }

    /** Any thread: a part was built. The game always tells the first graph, whoever it was built for. */
    public static boolean builtForOther(SectionOcclusionGraph graph, SectionRenderDispatcher.RenderSection section) {
        View filmView = film;
        if (filmView == null || graph != freeGraph) {
            return false;
        }
        if (((AccessorViewArea) filmView.area).flashback$getRenderSection(section.getSectionNode()) != section) {
            return false;
        }
        filmView.graph.schedulePropagationFrom(section);
        return true;
    }

    /** After the game collected what is in this frame: builds what is missing and collects it again, until it is all there. */
    public static void finish(Minecraft minecraft, Runnable collect) {
        boolean export = Flashback.isExporting();
        if (!export && !inFilm) {
            ReplayServer server = Flashback.getReplayServer();
            if (server == null || server.replayPaused || DualCamera.isActive()) {
                return;
            }
        }
        LevelRenderState state = ((AccessorLevelExtractor) minecraft.levelExtractor).flashback$getState();
        CameraRenderState camera = state.cameraRenderState;
        if (minecraft.levelRenderer.sectionRenderDispatcher() == null || minecraft.levelRenderer.viewArea() == null
                || camera == null || camera.cullFrustum == null || camera.isFrustumCaptured) {
            return;
        }
        if (export && cut) {
            cut = false;
            waitForLight(minecraft);
        }
        long until = System.nanoTime() + (export ? EXPORT_NANOS : LIVE_NANOS);
        boolean done;
        while (!(done = isDone(minecraft, state, camera)) && System.nanoTime() < until) {
            build(minecraft, state, camera, until);
            collect.run();
        }
        if (inFilm || export) {
            complete = done && isWorldThere(minecraft, camera.pos.x, camera.pos.z);
        }
    }

    private static int fov(Minecraft minecraft) {
        return minecraft.gameRenderer.gameRenderState().optionsRenderState.fov;
    }

    private static boolean isDone(Minecraft minecraft, LevelRenderState state, CameraRenderState camera) {
        if (!minecraft.level.lightUpdateQueue.isEmpty()) {
            return false;
        }
        SectionOcclusionGraph graph = minecraft.levelRenderer.sectionOcclusionGraph();
        graph.invalidateIfNeeded(camera, fov(minecraft));
        ChunkLoadingRenderState chunks = state.chunkLoadingRenderState;
        if (graph.needsFullUpdate || graph.fullUpdateTask != null && !graph.fullUpdateTask.isDone()
                || ((AccessorSectionOcclusionGraph) graph).flashback$needsFrustumUpdate().get()
                || !state.sectionUpdateRenderStates.isEmpty() || !chunks.loadedExpectedChunks.isEmpty()
                || !chunks.addedLoadedChunks.isEmpty() || !chunks.removedEmptySections.isEmpty()) {
            return false;
        }
        SectionUpdateTracker tracker = ((AccessorLevelExtractor) minecraft.levelExtractor).flashback$getTracker();
        for (SectionRenderDispatcher.RenderSection section : minecraft.levelRenderer.visibleSections()) {
            if (section.getSectionMesh() == CompiledSectionMesh.UNCOMPILED && tracker.hasAllNeighbors(minecraft.level, section.getSectionNode())) {
                return false;
            }
        }
        return true;
    }

    private static void build(Minecraft minecraft, LevelRenderState state, CameraRenderState camera, long until) {
        AccessorLevelRenderer renderer = (AccessorLevelRenderer) minecraft.levelRenderer;
        renderer.flashback$repositionCamera(camera);

        // The game takes in a few of them each frame, until then new places are black
        while (!minecraft.level.lightUpdateQueue.isEmpty() && System.nanoTime() < until) {
            minecraft.level.update();
        }

        List<SectionRenderDispatcher.RenderSection> waiting = new ArrayList<>();
        List<SectionRenderDispatcher.RenderSection> rebuilt = new ArrayList<>();
        List<SectionUpdateRenderState> updates = state.sectionUpdateRenderStates;
        for (SectionUpdateRenderState update : updates) {
            SectionRenderDispatcher.RenderSection section =
                ((AccessorViewArea) minecraft.levelRenderer.viewArea()).flashback$getRenderSection(update.sectionNode());
            if (section == null) {
                continue;
            }
            section.setFadeDuration(0L);
            section.setWasPreviouslyEmpty(false);
            if (updates.size() > BUILT_AT_ONCE) {
                section.compileAsync(update.region());
                (section.getSectionMesh() == CompiledSectionMesh.UNCOMPILED ? waiting : rebuilt).add(section);
            } else {
                section.compileSync(update.region());
            }
        }
        updates.clear();
        upload(minecraft);

        // Those that were already on their way. Parts without all their neighbours are never built, there is nothing to wait for
        SectionUpdateTracker tracker = ((AccessorLevelExtractor) minecraft.levelExtractor).flashback$getTracker();
        for (SectionRenderDispatcher.RenderSection section : minecraft.levelRenderer.visibleSections()) {
            if (section.getSectionMesh() == CompiledSectionMesh.UNCOMPILED && tracker.hasAllNeighbors(minecraft.level, section.getSectionNode())) {
                waiting.add(section);
            }
        }
        long enough = Math.min(until, System.nanoTime() + 200_000_000L);
        // One that nobody builds is not waited for, the next round asks for it again
        while (waiting.removeIf(section -> section.getSectionMesh() != CompiledSectionMesh.UNCOMPILED
                || !((RenderSectionExt) section).flashback$isBeingBuilt()) | !waiting.isEmpty()) {
            if (System.nanoTime() > enough) {
                break;
            }
            moment();
            upload(minecraft);
        }

        // These have a picture already, the one from before the change: nobody notices later that it is an old one
        while (rebuilt.removeIf(section -> !((RenderSectionExt) section).flashback$isBeingBuilt()) | !rebuilt.isEmpty()) {
            if (System.nanoTime() > until) {
                break;
            }
            moment();
            upload(minecraft);
        }
        upload(minecraft);

        SectionOcclusionGraph graph = minecraft.levelRenderer.sectionOcclusionGraph();
        graph.update(camera, fov(minecraft), state.chunkLoadingRenderState);
        Future<?> task = graph.fullUpdateTask;
        if (task != null && !task.isDone()) {
            try {
                task.get(Math.max(1L, until - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (Exception ignored) {
                // Not in time: the next frame goes on with it
            }
        }
    }

    /** A twentieth of a millisecond. A thread that goes to sleep for so little is back after one, in a hidden window after fifteen. */
    private static void moment() {
        long until = System.nanoTime() + 50_000L;
        while (System.nanoTime() < until) {
            Thread.onSpinWait();
        }
    }

    private static void upload(Minecraft minecraft) {
        SectionRenderDispatcher dispatcher = minecraft.levelRenderer.sectionRenderDispatcher();
        dispatcher.lock();
        try {
            dispatcher.uploadTerrainBuffersToGpu();
        } finally {
            dispatcher.unlock();
        }
    }
}
