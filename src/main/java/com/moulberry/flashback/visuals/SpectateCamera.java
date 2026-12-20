package com.moulberry.flashback.visuals;

import com.moulberry.flashback.editor.ui.DualCamera;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.editor.ui.windows.TimelineWindow;
import com.moulberry.flashback.keyframe.impl.SpectateKeyframe;
import com.moulberry.flashback.keyframe.types.SpectateKeyframeType;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorSceneHistoryAction;
import com.moulberry.flashback.state.EditorSceneHistoryEntry;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.combo_options.SpectateFollow;
import com.moulberry.flashback.editor.SelectedKeyframes;
import com.moulberry.flashback.playback.ReplayPlayer;
import com.moulberry.flashback.playback.ReplayServer;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.hurtingprojectile.AbstractHurtingProjectile;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Flashback 3.0: shared state for spectate keyframes.
 *
 * <ul>
 *     <li>Where a spectated entity's eyes are and which way it faces, for any kind of entity.</li>
 *     <li>The last place each spectated entity was seen, so the camera holds still if the entity disappears.</li>
 *     <li>Which entity the camera is "inside" in first person. That entity is not drawn, so its head and body
 *     don't block the view. The main view and the render camera view each have their own.</li>
 * </ul>
 */
public class SpectateCamera {

    /** The ways of looking that can be picked with one click. */
    public enum View {
        FIRST_PERSON, THIRD_PERSON, FRONT
    }

    /** Where the entity's eyes are, where it looks and which way its body points. */
    public record Anchor(Vec3 eye, float headYaw, float headPitch, float bodyYaw) {}

    private static final int MAX_REMEMBERED = 256;

    private static final Map<UUID, Anchor> lastAnchors = new ConcurrentHashMap<>();

    // The client only knows entities near the viewer. The replay server knows all of them, so it publishes where the
    // spectated ones are. That way the camera can jump to a mob that is far away.
    private static final Set<UUID> wantedFromServer = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Anchor> serverAnchors = new ConcurrentHashMap<>();

    private static volatile UUID hiddenInMainView = null;
    private static volatile UUID hiddenInRenderView = null;
    // Whose arm is drawn in first person, when the keyframe asks for it
    private static volatile UUID handInMainView = null;
    private static volatile UUID handInRenderView = null;

    // Live spectating (not on the timeline): perspective to switch to once the camera has moved into the entity
    private static UUID pendingLiveTarget = null;
    private static CameraType pendingLiveType = null;
    private static int pendingLiveTicks = 0;

    /**
     * The partial tick the entity is drawn with. While the replay is paused (or frozen) entities are drawn at the end
     * of the tick, so the camera has to use the same moment or it would sit next to the entity and shake.
     */
    public static float partialTick(Entity entity) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean frozen = minecraft.level != null && minecraft.level.tickRateManager().isEntityFrozen(entity);
        return minecraft.deltaTracker.getGameTimeDeltaPartialTick(!frozen);
    }

    /**
     * Works for every entity. A few of them store their rotation differently from what they look like in the world.
     */
    public static Anchor anchorOf(Entity entity, float partialTick) {
        Vec3 eye = entity.getEyePosition(partialTick);

        if (entity instanceof EnderDragon dragon) {
            // The dragon model is drawn backwards compared to its yaw, and its head is far in front of its position
            Vec3 head = dragon.head.getPosition(partialTick).add(0, dragon.head.getBbHeight() * 0.5, 0);
            if (head.distanceToSqr(eye) < 32 * 32) {
                eye = head;
            }
            float yaw = Mth.rotLerp(partialTick, dragon.yRotO, dragon.getYRot()) + 180.0f;
            return new Anchor(eye, yaw, 0.0f, yaw);
        }

        if (entity instanceof LivingEntity livingEntity) {
            return new Anchor(eye,
                Mth.rotLerp(partialTick, livingEntity.yHeadRotO, livingEntity.yHeadRot),
                livingEntity.getViewXRot(partialTick),
                Mth.rotLerp(partialTick, livingEntity.yBodyRotO, livingEntity.yBodyRot));
        }

        float yaw = entity.getViewYRot(partialTick);
        float pitch = entity.getViewXRot(partialTick);
        if (entity instanceof AbstractHurtingProjectile) {
            yaw += 180.0f;
        } else if (entity instanceof Projectile) {
            yaw = -yaw;
            pitch = -pitch;
        } else if (entity instanceof AbstractMinecart) {
            yaw -= 90.0f;
        }
        return new Anchor(eye, yaw, pitch, yaw);
    }

    /**
     * Where the spectated entity is right now. If the client doesn't have it, what the replay server says, and if it's
     * gone altogether, the last place it was seen. Null if it has never been seen.
     */
    @Nullable
    public static Anchor resolveAnchor(UUID target) {
        if (wantedFromServer.size() > MAX_REMEMBERED) {
            wantedFromServer.clear();
        }
        wantedFromServer.add(target);

        Anchor anchor;
        ClientLevel level = Minecraft.getInstance().level;
        Entity entity = level == null ? null : level.getEntities().get(target);
        if (entity != null && !entity.isRemoved()) {
            anchor = anchorOf(entity, partialTick(entity));
        } else {
            anchor = serverAnchors.get(target);
        }

        if (anchor == null) {
            return lastAnchors.get(target);
        }
        if (lastAnchors.size() > MAX_REMEMBERED) {
            lastAnchors.clear();
        }
        lastAnchors.put(target, anchor);
        return anchor;
    }

    /** Called on the replay server thread at the end of each tick. */
    public static void updateFromServer(Collection<ReplayPlayer> viewers) {
        if (viewers.isEmpty()) {
            serverAnchors.clear();
            return;
        }
        var level = viewers.iterator().next().level();
        for (UUID uuid : wantedFromServer) {
            Entity entity = level.getEntity(uuid);
            if (entity == null || entity.isRemoved()) {
                serverAnchors.remove(uuid);
            } else {
                serverAnchors.put(uuid, anchorOf(entity, 1.0f));
            }
        }
        serverAnchors.keySet().retainAll(wantedFromServer);
    }

    /** Forget everything from the previous replay. */
    public static void reset() {
        lastAnchors.clear();
        serverAnchors.clear();
        wantedFromServer.clear();
        hiddenInMainView = null;
        hiddenInRenderView = null;
        handInMainView = null;
        handInRenderView = null;
        pendingLiveTarget = null;
        pendingLiveType = null;
    }

    /**
     * Puts the free view into the entity straight away, without touching the timeline.
     */
    public static void spectateLive(Entity entity, View view) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() == null) {
            return;
        }
        minecraft.getConnection().sendCommand("spectate " + entity.getUUID());
        pendingLiveTarget = entity.getUUID();
        pendingLiveType = switch (view) {
            case FIRST_PERSON -> CameraType.FIRST_PERSON;
            case THIRD_PERSON -> CameraType.THIRD_PERSON_BACK;
            case FRONT -> CameraType.THIRD_PERSON_FRONT;
        };
        pendingLiveTicks = 100;
    }

    /** Called every client tick. The spectate command takes a moment, and the perspective is only allowed after it. */
    public static void clientTick() {
        if (pendingLiveTarget == null) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Entity camera = minecraft.getCameraEntity();
        if (camera != null && camera != minecraft.player && camera.getUUID().equals(pendingLiveTarget)) {
            minecraft.options.setCameraType(pendingLiveType);
            pendingLiveTarget = null;
        } else if (--pendingLiveTicks <= 0) {
            pendingLiveTarget = null;
        }
    }

    /** Far enough away to see the whole entity: 4 blocks for a player or zombie, more for a ghast or a dragon. */
    public static float defaultDistance(Entity entity) {
        float size = Math.max(entity.getBbHeight(), entity.getBbWidth());
        return Mth.clamp(1.0f + size * 1.6f, SpectateKeyframe.DEFAULT_DISTANCE, SpectateKeyframe.MAX_DISTANCE);
    }

    public static SpectateKeyframe createKeyframe(Entity entity, View view) {
        SpectateFollow follow = entity instanceof Player ? SpectateFollow.HEAD : SpectateFollow.BODY;
        return new SpectateKeyframe(entity.getUUID(), view != View.FIRST_PERSON, defaultDistance(entity),
            view == View.FRONT ? 180.0f : 0.0f, SpectateKeyframe.DEFAULT_PITCH, follow);
    }

    public static void setHiddenInMainView(@Nullable UUID uuid) {
        hiddenInMainView = uuid;
        handInMainView = null;
    }

    public static void setHiddenInRenderView(@Nullable UUID uuid) {
        hiddenInRenderView = uuid;
        handInRenderView = null;
    }

    public static void setHandInMainView(@Nullable UUID uuid) {
        handInMainView = uuid;
    }

    public static void setHandInRenderView(@Nullable UUID uuid) {
        handInRenderView = uuid;
    }

    /** The player whose arm belongs in the view that is drawn now. */
    @Nullable
    public static AbstractClientPlayer handPlayer() {
        AbstractClientPlayer player = playerOf(DualCamera.isRenderingSecondary() ? handInRenderView : handInMainView);
        return player != null && isHidden(player) ? player : null;
    }

    /** The player whose held item is kept up to date every tick: there is one arm for both views. */
    @Nullable
    public static AbstractClientPlayer handPlayerForTick() {
        AbstractClientPlayer player = playerOf(handInMainView);
        return player != null ? player : playerOf(handInRenderView);
    }

    @Nullable
    private static AbstractClientPlayer playerOf(@Nullable UUID uuid) {
        ClientLevel level = Minecraft.getInstance().level;
        return uuid != null && level != null && level.getEntities().get(uuid) instanceof AbstractClientPlayer player && !player.isRemoved() ? player : null;
    }

    public static boolean hasHiddenEntity() {
        return hiddenInMainView != null || hiddenInRenderView != null;
    }

    public static boolean isHidden(Entity entity) {
        UUID hidden = DualCamera.isRenderingSecondary() ? hiddenInRenderView : hiddenInMainView;
        if (hidden == null || !hidden.equals(entity.getUUID())) {
            return false;
        }

        // Only while the camera really is at the entity's eyes, so flying away in the free camera shows it again
        Minecraft minecraft = Minecraft.getInstance();
        Entity camera = minecraft.getCameraEntity();
        if (camera == null) {
            return false;
        }
        Vec3 cameraEye = camera.getEyePosition(minecraft.deltaTracker.getGameTimeDeltaPartialTick(true));
        return cameraEye.distanceToSqr(anchorOf(entity, partialTick(entity)).eye()) < 1.0;
    }

    /**
     * Adds a spectate keyframe for the entity at the timeline cursor, creating a "Spectate" track if there isn't one.
     */
    public static void insertKeyframe(Entity entity, View view) {
        EditorState editorState = EditorStateManager.getCurrent();
        if (editorState == null) {
            return;
        }

        int tick = TimelineWindow.getCursorTick();
        SpectateKeyframe keyframe = createKeyframe(entity, view);

        long stamp = editorState.acquireWrite();
        try {
            EditorScene scene = editorState.getCurrentScene(stamp);

            int trackIndex = -1;
            int disabledIndex = -1;
            List<KeyframeTrack> tracks = scene.keyframeTracks;
            for (int i = 0; i < tracks.size(); i++) {
                if (tracks.get(i).keyframeType == SpectateKeyframeType.INSTANCE) {
                    if (tracks.get(i).enabled) {
                        trackIndex = i;
                        break;
                    } else if (disabledIndex < 0) {
                        disabledIndex = i;
                    }
                }
            }
            if (trackIndex < 0) {
                trackIndex = disabledIndex;
            }
            if (trackIndex < 0) {
                trackIndex = tracks.size();
                scene.push(new EditorSceneHistoryEntry(
                    List.of(new EditorSceneHistoryAction.RemoveTrack(SpectateKeyframeType.INSTANCE, trackIndex)),
                    List.of(new EditorSceneHistoryAction.AddTrack(SpectateKeyframeType.INSTANCE, trackIndex)),
                    I18n.get("flashback.create_named_track", SpectateKeyframeType.INSTANCE.name())));
            }

            scene.setKeyframe(trackIndex, tick, keyframe);
            editorState.markDirty();
            TimelineWindow.setSelectedTrackIndex(trackIndex);

            // Select it, so distance and angle can be changed straight away in the Inspector
            IntSet ticks = new IntOpenHashSet();
            ticks.add(tick);
            List<SelectedKeyframes> selected = TimelineWindow.getSelectedKeyframesList();
            selected.clear();
            selected.add(new SelectedKeyframes(SpectateKeyframeType.INSTANCE, trackIndex, ticks));
        } finally {
            editorState.release(stamp);
        }

        ReplayServer replayServer = Flashback.getReplayServer();
        if (replayServer != null) {
            replayServer.forceApplyKeyframes.set(true);
        }

        ReplayUI.setInfoOverlayShort(I18n.get(view != View.FIRST_PERSON ? "flashback.spectate_keyframe.added_third" : "flashback.spectate_keyframe.added_first",
            entity.getName().getString(), tick));
    }

}
