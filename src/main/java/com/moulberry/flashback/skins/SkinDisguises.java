package com.moulberry.flashback.skins;

import com.mojang.authlib.GameProfile;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.mixin.visuals.WalkAnimationStateAccessor;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * Flashback 3.0: renders mobs that have a skin from the skin library as a player with that skin.
 * A client-only player (never added to the level) copies the mob's movement every frame and is rendered in its place.
 * It shares the mob's UUID, so the normal per-UUID skin override applies to it.
 */
public class SkinDisguises {

    private static final Map<Entity, RemotePlayer> DISGUISES = new WeakHashMap<>();
    private static final EquipmentSlot[] COPIED_SLOTS = new EquipmentSlot[]{
        EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    public static boolean canDisguise(Entity entity) {
        return entity instanceof LivingEntity && !(entity instanceof Avatar);
    }

    public static @Nullable RemotePlayer getDisguise(Entity entity) {
        if (!Flashback.isInReplay() || !canDisguise(entity)) {
            return null;
        }
        EditorState editorState = EditorStateManager.getCurrent();
        if (editorState == null || !editorState.skinOverrideFromFile.containsKey(entity.getUUID())) {
            return null;
        }
        if (!(entity.level() instanceof ClientLevel clientLevel)) {
            return null;
        }

        RemotePlayer disguise = DISGUISES.get(entity);
        if (disguise == null || disguise.level() != clientLevel) {
            String name = entity.getType().builtInRegistryHolder().key().identifier().getPath();
            if (name.length() > 16) {
                name = name.substring(0, 16);
            }
            disguise = new RemotePlayer(clientLevel, new GameProfile(entity.getUUID(), name));
            DISGUISES.put(entity, disguise);
        }

        copyState((LivingEntity) entity, disguise);
        return disguise;
    }

    private static void copyState(LivingEntity from, RemotePlayer to) {
        to.setPos(from.getX(), from.getY(), from.getZ());
        to.xo = from.xo;
        to.yo = from.yo;
        to.zo = from.zo;
        to.xOld = from.xOld;
        to.yOld = from.yOld;
        to.zOld = from.zOld;

        to.setYRot(from.getYRot());
        to.yRotO = from.yRotO;
        to.setXRot(from.getXRot());
        to.xRotO = from.xRotO;
        to.yBodyRot = from.yBodyRot;
        to.yBodyRotO = from.yBodyRotO;
        to.yHeadRot = from.yHeadRot;
        to.yHeadRotO = from.yHeadRotO;

        WalkAnimationStateAccessor fromWalk = (WalkAnimationStateAccessor) from.walkAnimation;
        WalkAnimationStateAccessor toWalk = (WalkAnimationStateAccessor) to.walkAnimation;
        toWalk.flashback$setPosition(fromWalk.flashback$getPosition());
        toWalk.flashback$setSpeed(fromWalk.flashback$getSpeed());
        toWalk.flashback$setSpeedOld(fromWalk.flashback$getSpeedOld());

        to.tickCount = from.tickCount;
        to.hurtTime = from.hurtTime;
        to.deathTime = from.deathTime;
        to.swinging = from.swinging;
        to.swingingArm = from.swingingArm;
        to.swingTime = from.swingTime;
        to.attackAnim = from.attackAnim;
        to.oAttackAnim = from.oAttackAnim;

        to.setOnGround(from.onGround());
        to.setShiftKeyDown(from.isShiftKeyDown());
        to.setInvisible(from.isInvisible());
        to.setGlowingTag(from.hasGlowingTag());
        to.setRemainingFireTicks(from.getRemainingFireTicks());

        Pose pose = from.getPose();
        if (pose == Pose.STANDING || pose == Pose.CROUCHING || pose == Pose.SLEEPING || pose == Pose.SWIMMING || pose == Pose.DYING) {
            to.setPose(pose);
        } else {
            to.setPose(Pose.STANDING);
        }

        for (EquipmentSlot slot : COPIED_SLOTS) {
            ItemStack stack = from.getItemBySlot(slot);
            if (to.getItemBySlot(slot) != stack) {
                to.setItemSlot(slot, stack);
            }
        }
    }

}
