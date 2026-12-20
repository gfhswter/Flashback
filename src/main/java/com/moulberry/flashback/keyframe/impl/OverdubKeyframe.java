package com.moulberry.flashback.keyframe.impl;

import com.google.gson.*;
import com.moulberry.flashback.editor.ui.ImGuiHelper;
import com.moulberry.flashback.editor.ui.UiKit;
import com.moulberry.flashback.keyframe.Keyframe;
import com.moulberry.flashback.keyframe.KeyframeType;
import com.moulberry.flashback.keyframe.change.KeyframeChange;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.keyframe.types.OverdubKeyframeType;
import com.moulberry.flashback.overdub.OverdubClips;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.overdub.OverdubTake;
import com.moulberry.flashback.overdub.OverdubTweak;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import imgui.moulberry90.ImDrawList;
import imgui.moulberry90.ImGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Type;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * A retake as a clip on the timeline: it starts at the keyframe's tick and is {@link #durationTicks} long.
 * Without a take it is an empty slot that says where and how long the next recording will be.
 */
public final class OverdubKeyframe extends Keyframe {
    public static final int DEFAULT_DURATION = 100;

    /** Ties the clip to its recordings: every attempt recorded into it carries the same slot. */
    public UUID slot = UUID.randomUUID();
    public @Nullable UUID takeId;
    public String name = "";
    public int durationTicks = DEFAULT_DURATION;
    public @Nullable UUID replacedPlayer;
    /** A new character: the recorded player whose skin it wears (null: the skin of the person recording). */
    public @Nullable UUID skinSource;
    /** A new character: where it stands when the take starts (without it: where the camera is). */
    public boolean hasStart;
    public double startX, startY, startZ;
    public float startYaw;
    /** After the clip the character leaves: a new one vanishes, a taken-over player goes on as recorded. */
    public boolean leaveAfterEnd;
    /** Length of the recording in the clip; the clip itself can be dragged shorter. */
    public int recordedTicks;
    /** Frames at the start of the recording the clip skips (its left edge was dragged in). */
    public int trimStartTicks;
    /** What the character carries when the take starts, as item SNBT: hotbar 0-8, off hand, head, chest, legs, feet. */
    public String[] loadout = new String[LOADOUT_SLOTS];
    public int selectedSlot;
    public static final int LOADOUT_SLOTS = 14;
    /** Only this clip is switched off; the eye of the track switches all of them. */
    public boolean hidden;
    /** Moved, scaled or calmed down without recording it again. */
    public OverdubTweak tweak = OverdubTweak.NONE;
    /** Set by the Inspector and the timeline right before {@link #renderEditKeyframe}: the tick this clip starts at. */
    public transient int editTick = -1;

    private static GameType gameType = GameType.CREATIVE;

    public OverdubKeyframe() {
        this.interpolationType(InterpolationType.HOLD);
    }

    @Override public KeyframeType<?> keyframeType() { return OverdubKeyframeType.INSTANCE; }

    @Override
    public Keyframe copy() {
        OverdubKeyframe copy = new OverdubKeyframe();
        copy.slot = this.slot;
        copy.takeId = this.takeId;
        copy.name = this.name;
        copy.durationTicks = this.durationTicks;
        copy.replacedPlayer = this.replacedPlayer;
        copy.skinSource = this.skinSource;
        copy.hasStart = this.hasStart;
        copy.startX = this.startX;
        copy.startY = this.startY;
        copy.startZ = this.startZ;
        copy.startYaw = this.startYaw;
        copy.leaveAfterEnd = this.leaveAfterEnd;
        copy.recordedTicks = this.recordedTicks;
        copy.trimStartTicks = this.trimStartTicks;
        copy.loadout = this.loadout.clone();
        copy.selectedSlot = this.selectedSlot;
        copy.hidden = this.hidden;
        copy.tweak = this.tweak;
        return copy;
    }

    @Override public KeyframeChange createChange() { return null; }
    @Override public KeyframeChange createSmoothInterpolatedChange(Keyframe p1, Keyframe p2, Keyframe p3, float t0, float t1, float t2, float t3, float amount) { return null; }
    @Override public KeyframeChange createHermiteInterpolatedChange(Map<Float, Keyframe> keyframes, float tick) { return null; }

    @Override
    public float getCustomWidthInTicks() {
        return Math.max(1, this.durationTicks);
    }

    @Override
    public void drawOnTimeline(ImDrawList drawList, int keyframeSize, float x, float y, int colour,
                               float timelineScale, float minTimelineX, float maxTimelineX, int tick, TreeMap<Integer, Keyframe> keyframeTimes) {
        float length = Math.max(keyframeSize * 2, this.durationTicks / timelineScale);
        var next = keyframeTimes.ceilingEntry(tick + 1);
        if (next != null) length = Math.min(length, Math.max(keyframeSize, (next.getKey() - tick) / timelineScale));
        float left = x;
        float right = x + length;
        int alpha = colour & 0xFF000000;
        if (this.hidden) alpha = (alpha >>> 1) & 0xFF000000;
        boolean recorded = this.takeId != null;
        // A recorded take is a solid clip; an empty slot is only an outline waiting for a recording
        drawList.addRectFilled(left, y - keyframeSize, right, y + keyframeSize, recorded ? (alpha | 0x3A3AC8) : (alpha >>> 2 & 0xFF000000 | 0x3A3AC8), 3);
        drawList.addRect(left, y - keyframeSize, right, y + keyframeSize, recorded ? (alpha | 0x6E6EFF) : (alpha | 0x5050C0), 3);
        String label = (recorded ? "" : "● ") + (this.name == null || this.name.isBlank() ? I18n.get("flashback.overdub.clip.unnamed") : this.name);
        float textLeft = Math.max(left, minTimelineX) + 4;
        if (right - textLeft > 12) {
            drawList.pushClipRect(Math.max(left, minTimelineX), y - keyframeSize, Math.min(right, maxTimelineX), y + keyframeSize, true);
            drawList.addText(textLeft, y - ImGui.getTextLineHeight() / 2, alpha | 0xFFFFFF, label);
            drawList.popClipRect();
        }
    }

    @Override
    public void renderEditKeyframe(Consumer<Consumer<Keyframe>> update) {
        EditorState editor = EditorStateManager.getCurrent();
        boolean recorded = this.takeId != null;
        boolean element = editor != null && OverdubClips.isElement(editor, this);
        UiKit.hint(I18n.get(element ? "flashback.overdub.clip.element_hint" : recorded ? "flashback.overdub.clip.recorded_hint" : "flashback.overdub.clip.empty_hint"));
        if (recorded && UiKit.checkbox(I18n.get("flashback.overdub.clip.visible"), !this.hidden)) {
            boolean hide = !this.hidden;
            update.accept(keyframe -> ((OverdubKeyframe) keyframe).hidden = hide);
        }

        // Straight to the take's character (or where it starts), as with its marker in the world
        OverdubClips.Spot spot = editor == null ? null : OverdubClips.spot(editor, this);
        if (spot != null) {
            if (ImGui.button(I18n.get("flashback.tp") + "##OverdubTeleport")) {
                OverdubClips.teleport(spot);
            }
        }

        var nameField = ImGuiHelper.createResizableImString(this.name == null ? "" : this.name);
        if (ImGui.inputText(I18n.get("flashback.overdub.take_name"), nameField)) {
            String value = ImGuiHelper.getString(nameField);
            update.accept(keyframe -> ((OverdubKeyframe) keyframe).name = value);
        }

        if (this.editTick >= 0) {
            ImGui.textDisabled(I18n.get("flashback.overdub.clip.range", UiKit.formatTime(this.editTick), UiKit.formatTime(this.editTick + this.durationTicks)));
        }
        if (recorded) {
            int full = this.recordedTicks > 0 ? this.recordedTicks : this.durationTicks;
            ImGui.textDisabled(I18n.get("flashback.overdub.clip.length_recorded", seconds(full)));
            if (this.trimStartTicks > 0 || this.durationTicks < full) {
                int cutEnd = Math.max(0, full - this.trimStartTicks - this.durationTicks);
                ImGui.textDisabled(I18n.get("flashback.overdub.clip.length_trimmed_edges", seconds(this.trimStartTicks), seconds(cutEnd)));
                ImGui.sameLine();
                if (ImGui.smallButton(I18n.get("flashback.overdub.clip.length_restore"))) {
                    UUID clipSlot = this.slot;
                    // Restoring the start moves the clip's keyframe, which can't happen while the panel holds the lock
                    Minecraft.getInstance().schedule(() -> {
                        EditorState current = EditorStateManager.getCurrent();
                        if (current != null) OverdubClips.restoreFull(current, clipSlot);
                    });
                }
            }
            UiKit.hint(I18n.get("flashback.overdub.clip.trim_edges_hint"));
        } else {
            int[] length = {this.durationTicks / 20};
            if (UiKit.length(I18n.get("flashback.overdub.clip.length"), length, 1, OverdubTake.MAX_DURATION_TICKS / 20, null)) {
                int ticks = length[0] * 20;
                update.accept(keyframe -> ((OverdubKeyframe) keyframe).durationTicks = ticks);
            }
        }

        if (recorded) renderTweak(update, element);
        // There is nobody in it to dress or to play
        if (element) return;

        Minecraft minecraft = Minecraft.getInstance();
        String selected = I18n.get("flashback.overdub.new_actor");
        if (minecraft.level != null && this.replacedPlayer != null) {
            selected = this.replacedPlayer.toString().substring(0, 8);
            for (Player player : minecraft.level.players()) if (player.getUUID().equals(this.replacedPlayer)) selected = player.getGameProfile().name();
        }
        if (ImGui.beginCombo(I18n.get("flashback.overdub.actor"), selected)) {
            if (ImGui.selectable(I18n.get("flashback.overdub.new_actor"), this.replacedPlayer == null)) {
                update.accept(keyframe -> ((OverdubKeyframe) keyframe).replacedPlayer = null);
            }
            if (minecraft.level != null) {
                for (Player player : minecraft.level.players()) {
                    if (player == minecraft.player || player.getId() < 0) continue;
                    UUID id = player.getUUID();
                    if (ImGui.selectable(player.getGameProfile().name() + "##OverdubActor" + id, id.equals(this.replacedPlayer))) {
                        // A taken-over player normally goes on with the recording once the clip is over
                        update.accept(keyframe -> {
                            ((OverdubKeyframe) keyframe).replacedPlayer = id;
                            ((OverdubKeyframe) keyframe).leaveAfterEnd = true;
                        });
                    }
                }
            }
            ImGui.endCombo();
        }

        if (this.replacedPlayer == null) renderNewCharacter(update, minecraft);

        renderLoadout(update);

        UiKit.section(I18n.get("flashback.overdub.clip.after_end"));
        if (UiKit.checkbox(I18n.get(this.replacedPlayer == null ? "flashback.overdub.clip.leave_new" : "flashback.overdub.clip.leave_replaced"), this.leaveAfterEnd)) {
            boolean leave = !this.leaveAfterEnd;
            update.accept(keyframe -> ((OverdubKeyframe) keyframe).leaveAfterEnd = leave);
        }
        UiKit.hint(I18n.get("flashback.overdub.clip.after_end_hint"));

        UiKit.section(I18n.get("flashback.overdub.clip.recording"));
        ImGui.text(I18n.get("flashback.export_world.game_mode"));
        for (GameType type : new GameType[]{GameType.CREATIVE, GameType.SURVIVAL, GameType.ADVENTURE}) {
            ImGui.sameLine();
            if (ImGui.radioButton(type.getShortDisplayName().getString(), gameType == type)) gameType = type;
        }
        OverdubClips.renderRecordingOptions();

        boolean busy = OverdubSession.isBusy() || OverdubSession.isRetakePending() || this.editTick < 0;
        if (busy) ImGui.beginDisabled();
        boolean recordPressed = UiKit.primaryButton(I18n.get(recorded ? "flashback.overdub.clip.record_again" : "flashback.overdub.clip.record") + "##OverdubRecord");
        if (recordPressed) {
            int tick = this.editTick;
            GameType mode = gameType;
            OverdubKeyframe clip = (OverdubKeyframe) this.copy();
            // Naming the attempt reads the project, which can't happen while the panel holds the lock
            Minecraft.getInstance().schedule(() -> clip.startRecording(tick, mode));
        }
        if (busy) ImGui.endDisabled();
        if (OverdubSession.isBusy()) ImGui.textDisabled(OverdubSession.stage().name());
        else if (!OverdubSession.lastError().isEmpty()) ImGui.textWrapped(OverdubSession.lastError());
        else if (!OverdubSession.lastNotice().isEmpty()) ImGui.textWrapped(OverdubSession.lastNotice());
        UiKit.hint(I18n.get("flashback.overdub.clip.record_hint", com.moulberry.flashback.Flashback.retakeOverdubKeyBind.getTranslatedKeyMessage().getString()));

        if (editor != null) {
            boolean header = false;
            for (OverdubTake.Reference take : editor.overdubTakes) {
                if (take == null || take.id == null || !this.slot.equals(take.slot)) continue;
                if (!header) { UiKit.section(I18n.get("flashback.overdub.clip.attempts")); header = true; }
                String takeName = take.name == null || take.name.isBlank() ? take.id.toString().substring(0, 8) : take.name;
                boolean current = take.id.equals(this.takeId);
                if (ImGui.radioButton(takeName + "  " + seconds(take.durationTicks) + "##" + take.id, current) && !current) {
                    UUID id = take.id;
                    int duration = take.durationTicks;
                    String attemptName = takeName;
                    update.accept(keyframe -> {
                        ((OverdubKeyframe) keyframe).takeId = id;
                        ((OverdubKeyframe) keyframe).name = attemptName;
                        ((OverdubKeyframe) keyframe).durationTicks = duration;
                        ((OverdubKeyframe) keyframe).recordedTicks = duration;
                        ((OverdubKeyframe) keyframe).trimStartTicks = 0;
                    });
                }
            }
        }
    }

    /**
     * Not while holding the editor lock: records this clip from {@code tick}. A clip without a name gets the next
     * number, a recorded one its next attempt.
     */
    public void startRecording(int tick, GameType mode) {
        startRecording(tick, mode, -1);
    }

    /** As {@link #startRecording(int, GameType)} with a length limit in ticks: 0 until ended by hand, -1 as the clip has it. */
    public void startRecording(int tick, GameType mode, int length) {
        boolean recorded = this.takeId != null;
        EditorState editor = EditorStateManager.getCurrent();
        String takeName = this.name;
        if (takeName == null || takeName.isBlank()) {
            takeName = editor != null ? OverdubClips.nextTakeName(editor) : I18n.get("flashback.overdub.clip.unnamed");
        }
        if (recorded) {
            takeName = editor != null ? OverdubClips.nextAttemptName(editor, this.slot, takeName) : OverdubSession.nextAttemptName(takeName);
        }
        UUID target = this.replacedPlayer;
        // A recorded clip keeps its length for the next attempt, so every attempt fits the same place
        int limit = length >= 0 ? length : recorded && this.recordedTicks > 0 ? Math.max(this.recordedTicks, this.durationTicks) : this.durationTicks;
        OverdubSession.Setup setup = new OverdubSession.Setup(target != null ? null : this.skinSource,
            target == null && this.hasStart ? new net.minecraft.world.phys.Vec3(this.startX, this.startY, this.startZ) : null, this.startYaw,
            this.loadout.clone(), this.selectedSlot);
        OverdubSession.startAt(tick, takeName, mode, target, this.slot, limit, setup);
    }

    /** Place, size and calm of a recorded clip. */
    private void renderTweak(Consumer<Consumer<Keyframe>> update, boolean element) {
        UiKit.section(I18n.get("flashback.overdub.clip.tweak"));
        OverdubTweak now = this.tweak;
        float[] move = {(float) now.x(), (float) now.y(), (float) now.z()};
        if (ImGui.dragFloat3(I18n.get("flashback.overdub.clip.move") + "##OverdubMove", move, 0.05f, -1000, 1000, "%.2f")) {
            setTweak(update, now.withMove(move[0], move[1], move[2]));
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip(I18n.get("flashback.overdub.clip.move_tooltip"));
        OverdubClips.Contents contents = element ? OverdubClips.contents(this) : null;
        if (contents != null && contents.text() != null) {
            var field = ImGuiHelper.createResizableImString(now.text().isEmpty() ? contents.text().replace("\n", "\\n") : now.text());
            if (ImGui.inputText(I18n.get("flashback.overdub.clip.text") + "##OverdubText", field)) {
                String typed = ImGuiHelper.getString(field);
                setTweak(update, now.withText(typed.equals(contents.text().replace("\n", "\\n")) ? "" : typed));
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip(I18n.get("flashback.overdub.clip.text_tooltip"));
            int rgb = now.color() < 0 ? 0xFFFFFF : now.color();
            float[] color = {(rgb >> 16 & 255) / 255f, (rgb >> 8 & 255) / 255f, (rgb & 255) / 255f};
            if (ImGui.colorEdit3(I18n.get("flashback.overdub.clip.text_color") + "##OverdubTextColor", color)) {
                setTweak(update, now.withColor(Math.round(color[0] * 255) << 16 | Math.round(color[1] * 255) << 8 | Math.round(color[2] * 255)));
            }
        }
        if (contents != null && contents.things()) {
            float[] scale = {now.scale() * 100};
            if (UiKit.slider(I18n.get("flashback.overdub.clip.scale"), scale, 10, 300, "%.0f%%")) {
                setTweak(update, now.withScale(scale[0] / 100));
            }
            if (contents.text() == null && UiKit.checkbox(I18n.get("flashback.overdub.clip.calm"), now.calm())) {
                setTweak(update, now.withCalm(!now.calm()));
            }
            if (contents.text() == null && ImGui.isItemHovered()) ImGui.setTooltip(I18n.get("flashback.overdub.clip.calm_tooltip"));
        }
        if (contents != null && contents.particles()) {
            float[] amount = {now.particles() * 100};
            if (UiKit.slider(I18n.get("flashback.overdub.clip.particles"), amount, 0, 300, "%.0f%%")) {
                setTweak(update, now.withParticles(amount[0] / 100));
            }
        }
        if (!now.equals(OverdubTweak.NONE) && ImGui.button(I18n.get("flashback.overdub.clip.tweak_reset") + "##OverdubTweak")) {
            setTweak(update, OverdubTweak.NONE);
        }
    }

    private static void setTweak(Consumer<Consumer<Keyframe>> update, OverdubTweak tweak) {
        update.accept(keyframe -> ((OverdubKeyframe) keyframe).tweak = tweak);
    }

    private static final String[] SLOT_KEYS = {"hotbar", "hotbar", "hotbar", "hotbar", "hotbar", "hotbar", "hotbar", "hotbar", "hotbar",
        "off_hand", "head", "chest", "legs", "feet"};

    /** What the character holds and wears when the take starts. Empty slots keep what a taken-over player had. */
    private void renderLoadout(Consumer<Consumer<Keyframe>> update) {
        int filled = 0;
        for (String item : this.loadout) if (item != null) filled++;
        String title = I18n.get("flashback.overdub.clip.loadout") + (filled > 0 ? "  (" + filled + ")" : "") + "###OverdubLoadout";
        boolean open = ImGui.collapsingHeader(title);
        if (!open) return;
        UiKit.hint(I18n.get("flashback.overdub.clip.loadout_hint"));
        for (int i = 0; i < LOADOUT_SLOTS; i++) {
            int slotIndex = i;
            String label = i < 9 ? I18n.get("flashback.overdub.clip.slot.hotbar", i + 1) : I18n.get("flashback.overdub.clip.slot." + SLOT_KEYS[i]);
            if (i < 9) {
                if (ImGui.radioButton("##OverdubSelected" + i, this.selectedSlot == i)) {
                    update.accept(keyframe -> ((OverdubKeyframe) keyframe).selectedSlot = slotIndex);
                }
                ImGui.sameLine();
            }
            var field = ImGuiHelper.createResizableImString(shownItem(this.loadout[i]));
            ImGui.setNextItemWidth(UiKit.s(150));
            if (ImGui.inputText(label + "##OverdubSlot" + i, field, imgui.moulberry90.flag.ImGuiInputTextFlags.EnterReturnsTrue)) {
                String item = typedItem(ImGuiHelper.getString(field));
                update.accept(keyframe -> {
                    OverdubKeyframe clip = (OverdubKeyframe) keyframe;
                    clip.loadout = clip.loadout.clone();
                    clip.loadout[slotIndex] = item;
                });
            }
        }
        if (filled > 0 && ImGui.button(I18n.get("flashback.overdub.clip.loadout_clear"))) {
            update.accept(keyframe -> ((OverdubKeyframe) keyframe).loadout = new String[LOADOUT_SLOTS]);
        }
    }

    /** What was typed for an item, read back out of its SNBT ("arrow 64"). */
    private static String shownItem(@Nullable String snbt) {
        if (snbt == null) return "";
        try {
            var tag = net.minecraft.nbt.TagParser.parseCompoundFully(snbt);
            String id = tag.getStringOr("id", "");
            if (id.startsWith("minecraft:")) id = id.substring("minecraft:".length());
            int count = tag.getIntOr("count", 1);
            return count > 1 ? id + " " + count : id;
        } catch (Exception e) {
            return "";
        }
    }

    /** "diamond_sword" or "arrow 64" as item SNBT, or null when there is no such item. */
    private static @Nullable String typedItem(String text) {
        String[] parts = text.strip().toLowerCase(java.util.Locale.ROOT).split("\\s+");
        if (parts.length == 0 || parts[0].isEmpty()) return null;
        var id = net.minecraft.resources.Identifier.tryParse(parts[0].contains(":") ? parts[0] : "minecraft:" + parts[0]);
        if (id == null || !net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(id)) return null;
        int count = 1;
        if (parts.length > 1) {
            try { count = Math.clamp(Integer.parseInt(parts[1]), 1, 99); } catch (NumberFormatException ignored) {}
        }
        return "{count:" + count + ",id:\"" + id + "\"}";
    }

    /** Skin, place and facing of a character that isn't taken over from the recording. */
    private void renderNewCharacter(Consumer<Consumer<Keyframe>> update, Minecraft minecraft) {
        UiKit.section(I18n.get("flashback.overdub.clip.character"));
        // Own skin, a player of the recording or the skin library (a recorded take changes at once)
        EditorState editor = EditorStateManager.getCurrent();
        UUID worn = this.skinSource;
        UUID actor = editor == null ? null : OverdubClips.actorOf(editor, this);
        if (actor != null) {
            // The skin may have been changed on the character itself since the recording
            UUID applied = com.moulberry.flashback.skins.SkinLibrary.appliedSource(editor, actor);
            if (applied != null) worn = applied;
        }
        String own = I18n.get("flashback.overdub.clip.own_skin");
        if (ImGui.beginCombo(I18n.get("flashback.looks.skin") + "##OverdubSkin", worn == null ? own : skinName(minecraft, worn))) {
            if (ImGui.selectable(own, worn == null)) pickSkin(update, editor, actor, null);
            if (minecraft.level != null) {
                for (Player player : minecraft.level.players()) {
                    if (player == minecraft.player || player.getId() < 0) continue;
                    UUID id = player.getUUID();
                    if (ImGui.selectable(player.getGameProfile().name() + "##OverdubSkin" + id, id.equals(worn))) pickSkin(update, editor, actor, id);
                }
            }
            for (var entry : com.moulberry.flashback.skins.SkinLibrary.getEntries()) {
                UUID id = com.moulberry.flashback.skins.SkinLibrary.sourceOf(entry);
                if (ImGui.selectable(entry.category + " / " + entry.name + "##OverdubSkin" + id, id.equals(worn))) pickSkin(update, editor, actor, id);
            }
            ImGui.endCombo();
        }
        var camera = minecraft.getCameraEntity();
        if (camera != null && ImGui.button(I18n.get("flashback.overdub.clip.start_here"))) {
            double x = camera.getX(), y = camera.getY(), z = camera.getZ();
            float yaw = net.minecraft.util.Mth.wrapDegrees(camera.getYRot());
            update.accept(keyframe -> {
                OverdubKeyframe clip = (OverdubKeyframe) keyframe;
                clip.hasStart = true;
                clip.startX = x; clip.startY = y; clip.startZ = z;
                clip.startYaw = yaw;
            });
        }
        if (this.hasStart) {
            ImGui.sameLine();
            if (ImGui.button(I18n.get("flashback.overdub.clip.start_show"))) {
                OverdubClips.teleport(new OverdubClips.Spot(this.startX, this.startY, this.startZ, this.startYaw));
            }
            ImGui.sameLine();
            if (ImGui.button(I18n.get("flashback.overdub.clip.start_clear"))) {
                update.accept(keyframe -> ((OverdubKeyframe) keyframe).hasStart = false);
            }
            ImGui.textDisabled(String.format(java.util.Locale.ROOT, "%.1f  %.1f  %.1f", this.startX, this.startY, this.startZ));
            float[] yaw = {this.startYaw};
            if (UiKit.slider(I18n.get("flashback.overdub.clip.start_yaw"), yaw, -180, 180, "%.0f\u00b0")) {
                update.accept(keyframe -> ((OverdubKeyframe) keyframe).startYaw = yaw[0]);
            }
        } else {
            UiKit.hint(I18n.get("flashback.overdub.clip.start_hint"));
        }
    }

    private static String skinName(Minecraft minecraft, UUID source) {
        for (var entry : com.moulberry.flashback.skins.SkinLibrary.getEntries()) {
            if (com.moulberry.flashback.skins.SkinLibrary.sourceOf(entry).equals(source)) return entry.name;
        }
        if (minecraft.level != null) {
            for (Player player : minecraft.level.players()) if (player.getUUID().equals(source)) return player.getGameProfile().name();
        }
        return source.toString().substring(0, 8);
    }

    private void pickSkin(Consumer<Consumer<Keyframe>> update, @Nullable EditorState editor, @Nullable UUID actor, @Nullable UUID source) {
        update.accept(keyframe -> ((OverdubKeyframe) keyframe).skinSource = source);
        if (actor != null && editor != null) {
            UUID clipSlot = this.slot;
            // Takes the editor lock itself, which the panel holds now
            Minecraft.getInstance().schedule(() -> OverdubClips.applySkin(editor, clipSlot, source));
        }
    }

    private static String seconds(int ticks) {
        return String.format(java.util.Locale.ROOT, "%.1f s", ticks / 20f);
    }

    private static double number(JsonObject object, String key, double missing) {
        return object.has(key) ? object.get(key).getAsDouble() : missing;
    }

    public static final class TypeAdapter implements JsonSerializer<OverdubKeyframe>, JsonDeserializer<OverdubKeyframe> {
        @Override
        public OverdubKeyframe deserialize(JsonElement json, Type type, JsonDeserializationContext context) {
            JsonObject object = json.getAsJsonObject();
            OverdubKeyframe keyframe = new OverdubKeyframe();
            if (object.has("slot")) keyframe.slot = UUID.fromString(object.get("slot").getAsString());
            if (object.has("take")) keyframe.takeId = UUID.fromString(object.get("take").getAsString());
            if (object.has("name")) keyframe.name = object.get("name").getAsString();
            if (object.has("duration")) keyframe.durationTicks = Math.clamp(object.get("duration").getAsInt(), 1, OverdubTake.MAX_DURATION_TICKS);
            if (object.has("replaced_player")) keyframe.replacedPlayer = UUID.fromString(object.get("replaced_player").getAsString());
            if (object.has("recorded")) keyframe.recordedTicks = object.get("recorded").getAsInt();
            if (object.has("trim_start")) keyframe.trimStartTicks = Math.clamp(object.get("trim_start").getAsInt(), 0, OverdubTake.MAX_DURATION_TICKS);
            if (object.has("hidden")) keyframe.hidden = object.get("hidden").getAsBoolean();
            if (object.has("tweak")) {
                JsonObject tweak = object.getAsJsonObject("tweak");
                keyframe.tweak = new OverdubTweak(number(tweak, "x", 0), number(tweak, "y", 0), number(tweak, "z", 0),
                    (float) number(tweak, "scale", 1), tweak.has("calm") && tweak.get("calm").getAsBoolean(), (float) number(tweak, "particles", 1),
                    tweak.has("text") ? tweak.get("text").getAsString() : "", (int) number(tweak, "color", -1));
            }
            if (object.has("selected_slot")) keyframe.selectedSlot = Math.clamp(object.get("selected_slot").getAsInt(), 0, 8);
            if (object.has("loadout")) {
                JsonArray items = object.getAsJsonArray("loadout");
                for (int i = 0; i < Math.min(items.size(), LOADOUT_SLOTS); i++) {
                    if (!items.get(i).isJsonNull()) keyframe.loadout[i] = items.get(i).getAsString();
                }
            }
            if (object.has("leave_after_end")) keyframe.leaveAfterEnd = object.get("leave_after_end").getAsBoolean();
            if (object.has("skin_source")) keyframe.skinSource = UUID.fromString(object.get("skin_source").getAsString());
            if (object.has("start")) {
                JsonArray start = object.getAsJsonArray("start");
                keyframe.hasStart = true;
                keyframe.startX = start.get(0).getAsDouble();
                keyframe.startY = start.get(1).getAsDouble();
                keyframe.startZ = start.get(2).getAsDouble();
                keyframe.startYaw = start.get(3).getAsFloat();
            }
            return keyframe;
        }

        @Override
        public JsonElement serialize(OverdubKeyframe value, Type type, JsonSerializationContext context) {
            JsonObject object = new JsonObject();
            object.addProperty("type", "overdub");
            object.add("interpolation_type", context.serialize(value.interpolationType()));
            object.addProperty("slot", value.slot.toString());
            if (value.takeId != null) object.addProperty("take", value.takeId.toString());
            object.addProperty("name", value.name == null ? "" : value.name);
            object.addProperty("duration", value.durationTicks);
            if (value.replacedPlayer != null) object.addProperty("replaced_player", value.replacedPlayer.toString());
            if (value.leaveAfterEnd) object.addProperty("leave_after_end", true);
            if (value.recordedTicks > 0) object.addProperty("recorded", value.recordedTicks);
            if (value.trimStartTicks > 0) object.addProperty("trim_start", value.trimStartTicks);
            if (value.hidden) object.addProperty("hidden", true);
            if (!value.tweak.equals(OverdubTweak.NONE)) {
                JsonObject tweak = new JsonObject();
                tweak.addProperty("x", value.tweak.x());
                tweak.addProperty("y", value.tweak.y());
                tweak.addProperty("z", value.tweak.z());
                tweak.addProperty("scale", value.tweak.scale());
                tweak.addProperty("calm", value.tweak.calm());
                if (value.tweak.particles() != 1) tweak.addProperty("particles", value.tweak.particles());
                if (!value.tweak.text().isEmpty()) tweak.addProperty("text", value.tweak.text());
                if (value.tweak.color() >= 0) tweak.addProperty("color", value.tweak.color());
                object.add("tweak", tweak);
            }
            boolean anyItem = false;
            for (String item : value.loadout) if (item != null) anyItem = true;
            if (anyItem) {
                JsonArray items = new JsonArray();
                for (String item : value.loadout) items.add(item == null ? JsonNull.INSTANCE : new JsonPrimitive(item));
                object.add("loadout", items);
                object.addProperty("selected_slot", value.selectedSlot);
            }
            if (value.skinSource != null) object.addProperty("skin_source", value.skinSource.toString());
            if (value.hasStart) {
                JsonArray start = new JsonArray();
                start.add(value.startX);
                start.add(value.startY);
                start.add(value.startZ);
                start.add(value.startYaw);
                object.add("start", start);
            }
            return object;
        }
    }
}
