package com.moulberry.flashback.editor.ui;

import com.moulberry.flashback.keyframe.types.TrackEntityKeyframeType;
import imgui.moulberry90.ImGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Flashback 3.0: picks who to spectate, from a list of the players and mobs nearby (closest first) or by pointing the
 * camera at any entity.
 */
public class SpectateEntityPicker {

    private static final int MAX_LISTED = 200;

    private record Candidate(Entity entity, double distance) {}

    /**
     * @return the newly picked entity, or null if nothing was picked this frame
     */
    public static @Nullable UUID render(@Nullable UUID current) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return null;
        }

        UUID picked = null;

        String label;
        if (current == null) {
            label = I18n.get("flashback.spectate_keyframe.pick_entity");
        } else {
            Entity entity = level.getEntities().get(current);
            label = entity != null ? entity.getName().getString() : I18n.get("flashback.spectate_keyframe.not_here");
        }

        ImGui.setNextItemWidth(200);
        if (ImGui.beginCombo(I18n.get("flashback.spectate_keyframe.entity") + "##SpectateEntity", label)) {
            for (Candidate candidate : findNearby(minecraft, level)) {
                UUID uuid = candidate.entity().getUUID();
                String text = candidate.entity().getName().getString() + " (" + Math.round(candidate.distance()) + " m)##" + uuid;
                if (ImGui.selectable(text, uuid.equals(current))) {
                    picked = uuid;
                }
            }
            ImGui.endCombo();
        }

        if (ImGui.button(I18n.get("flashback.track_entity.pick_looked_at") + "##SpectatePickLookedAt")) {
            Entity entity = TrackEntityKeyframeType.findEntityInFrontOfCamera();
            if (entity != null) {
                picked = entity.getUUID();
            } else {
                ReplayUI.setInfoOverlayShort(I18n.get("flashback.spectate_keyframe.nothing_looked_at"));
            }
        }
        ImGuiHelper.tooltip(I18n.get("flashback.spectate_keyframe.pick_looked_at_tooltip"));

        return picked;
    }

    private static List<Candidate> findNearby(Minecraft minecraft, ClientLevel level) {
        Entity camera = minecraft.getCameraEntity();
        Vec3 from = camera == null ? Vec3.ZERO : camera.position();

        List<Candidate> candidates = new ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof LivingEntity && entity != minecraft.player) {
                candidates.add(new Candidate(entity, Math.sqrt(entity.distanceToSqr(from))));
            }
        }
        candidates.sort(Comparator.comparingDouble(Candidate::distance));
        return candidates.size() > MAX_LISTED ? candidates.subList(0, MAX_LISTED) : candidates;
    }

}
