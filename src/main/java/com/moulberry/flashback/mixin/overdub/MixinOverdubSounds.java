package com.moulberry.flashback.mixin.overdub;

import com.moulberry.flashback.overdub.OverdubRecorder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * What the world of a take plays and shows that is never saved: sounds (also those vanilla leaves to the client of the
 * player who made them), explosions, particles and level events.
 */
@Mixin(ServerLevel.class)
public abstract class MixinOverdubSounds {

    @Inject(method = "playSeededSound(Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
        at = @At("HEAD"))
    private void flashback$noteSound(@Nullable Entity except, double x, double y, double z, Holder<SoundEvent> sound, SoundSource source,
                                     float volume, float pitch, long seed, CallbackInfo ci) {
        OverdubRecorder.noteSound((ServerLevel) (Object) this, x, y, z, sound, source, volume, pitch, seed);
    }

    @Inject(method = "playSeededSound(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
        at = @At("HEAD"))
    private void flashback$noteEntitySound(@Nullable Entity except, Entity from, Holder<SoundEvent> sound, SoundSource source,
                                           float volume, float pitch, long seed, CallbackInfo ci) {
        OverdubRecorder.noteSound((ServerLevel) (Object) this, from.getX(), from.getY(), from.getZ(), sound, source, volume, pitch, seed);
    }

    @ModifyArg(method = "explode", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;send(Lnet/minecraft/network/protocol/Packet;)V"))
    private Packet<?> flashback$noteExplosion(Packet<?> packet) {
        if (packet instanceof ClientboundExplodePacket explosion) OverdubRecorder.noteExplosion((ServerLevel) (Object) this, explosion);
        return packet;
    }

    @Inject(method = "sendParticles(Lnet/minecraft/server/level/ServerPlayer;ZDDDLnet/minecraft/network/protocol/Packet;)Z", at = @At("HEAD"))
    private void flashback$noteParticles(ServerPlayer receiver, boolean overrideLimiter, double x, double y, double z, Packet<?> packet,
                                         CallbackInfoReturnable<Boolean> cir) {
        if (packet instanceof ClientboundLevelParticlesPacket particles) OverdubRecorder.noteParticles((ServerLevel) (Object) this, receiver, particles);
    }

    @Inject(method = "levelEvent(Lnet/minecraft/world/entity/Entity;ILnet/minecraft/core/BlockPos;I)V", at = @At("HEAD"))
    private void flashback$noteLevelEvent(@Nullable Entity except, int type, BlockPos pos, int data, CallbackInfo ci) {
        OverdubRecorder.noteLevelEvent((ServerLevel) (Object) this, type, pos, data);
    }
}
