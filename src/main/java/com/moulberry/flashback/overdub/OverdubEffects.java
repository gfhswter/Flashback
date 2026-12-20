package com.moulberry.flashback.overdub;

import com.mojang.serialization.Codec;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.particles.ExplosionParticleInfo;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;

/**
 * What the server of a take only sends to the client and never saves: explosions, particles, level events, lightning,
 * item pickups and critical hits. They go into the frame's data by name, so a take still plays with another mod list.
 */
public final class OverdubEffects {
    /** In an actor frame's data: the list of what happened on this tick. */
    public static final String KEY = "OverdubEffects";
    /** In an actor frame's data: where the character's fishing hook is on this tick. */
    public static final String HOOK_KEY = "OverdubHook";

    public static final String EXPLOSION = "explosion", PARTICLES = "particles", LEVEL_EVENT = "levelEvent",
        LIGHTNING = "lightning", PICKUP = "pickup", CRIT = "crit", CRACK = "crack", LID = "lid";

    private static final Codec<WeightedList<ExplosionParticleInfo>> BLOCK_PARTICLES = WeightedList.codec(ExplosionParticleInfo.CODEC);

    private OverdubEffects() {}

    private static CompoundTag effect(String kind) {
        CompoundTag tag = new CompoundTag();
        tag.putString("kind", kind);
        return tag;
    }

    private static void putPosition(CompoundTag tag, double x, double y, double z) {
        tag.putDouble("x", x);
        tag.putDouble("y", y);
        tag.putDouble("z", z);
    }

    public static @Nullable CompoundTag explosion(ClientboundExplodePacket packet, HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        Tag particle = ParticleTypes.CODEC.encodeStart(ops, packet.explosionParticle()).result().orElse(null);
        Tag blocks = BLOCK_PARTICLES.encodeStart(ops, packet.blockParticles()).result().orElse(null);
        if (particle == null || blocks == null) return null;
        CompoundTag tag = effect(EXPLOSION);
        putPosition(tag, packet.center().x, packet.center().y, packet.center().z);
        tag.putFloat("radius", packet.radius());
        tag.putInt("blocks", packet.blockCount());
        tag.put("particle", particle);
        tag.put("blockParticles", blocks);
        tag.putString("sound", packet.explosionSound().value().location().toString());
        return tag;
    }

    /** The viewer is never pushed by it: that part of the packet was for the player of the take. */
    static @Nullable ClientboundExplodePacket explosion(CompoundTag tag, HolderLookup.Provider registries) {
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        Tag particleTag = tag.get("particle"), blocksTag = tag.get("blockParticles");
        Holder<SoundEvent> sound = sound(tag.getStringOr("sound", ""));
        if (particleTag == null || blocksTag == null || sound == null) return null;
        ParticleOptions particle = ParticleTypes.CODEC.parse(ops, particleTag).result().orElse(null);
        if (particle == null) return null;
        WeightedList<ExplosionParticleInfo> blocks = BLOCK_PARTICLES.parse(ops, blocksTag).result().orElseGet(WeightedList::of);
        return new ClientboundExplodePacket(new Vec3(tag.getDoubleOr("x", 0), tag.getDoubleOr("y", 0), tag.getDoubleOr("z", 0)),
            tag.getFloatOr("radius", 4), tag.getIntOr("blocks", 0), Optional.empty(), particle, sound, blocks);
    }

    public static @Nullable CompoundTag particles(ClientboundLevelParticlesPacket packet, HolderLookup.Provider registries) {
        Tag particle = ParticleTypes.CODEC.encodeStart(registries.createSerializationContext(NbtOps.INSTANCE), packet.getParticle()).result().orElse(null);
        if (particle == null) return null;
        CompoundTag tag = effect(PARTICLES);
        tag.put("particle", particle);
        tag.putBoolean("override", packet.isOverrideLimiter());
        tag.putBoolean("always", packet.alwaysShow());
        putPosition(tag, packet.getX(), packet.getY(), packet.getZ());
        tag.putFloat("dx", packet.getXDist());
        tag.putFloat("dy", packet.getYDist());
        tag.putFloat("dz", packet.getZDist());
        tag.putFloat("speed", packet.getMaxSpeed());
        tag.putInt("count", packet.getCount());
        return tag;
    }

    static @Nullable ClientboundLevelParticlesPacket particles(CompoundTag tag, HolderLookup.Provider registries) {
        Tag particleTag = tag.get("particle");
        if (particleTag == null) return null;
        ParticleOptions particle = ParticleTypes.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), particleTag).result().orElse(null);
        if (particle == null) return null;
        return new ClientboundLevelParticlesPacket(particle, tag.getBooleanOr("override", false), tag.getBooleanOr("always", false),
            tag.getDoubleOr("x", 0), tag.getDoubleOr("y", 0), tag.getDoubleOr("z", 0),
            tag.getFloatOr("dx", 0), tag.getFloatOr("dy", 0), tag.getFloatOr("dz", 0), tag.getFloatOr("speed", 0), tag.getIntOr("count", 0));
    }

    public static CompoundTag levelEvent(int type, BlockPos pos, int data) {
        CompoundTag tag = effect(LEVEL_EVENT);
        tag.putInt("type", type);
        tag.putLong("pos", pos.asLong());
        tag.putInt("data", data);
        return tag;
    }

    static ClientboundLevelEventPacket levelEvent(CompoundTag tag) {
        return new ClientboundLevelEventPacket(tag.getIntOr("type", 0), BlockPos.of(tag.getLongOr("pos", 0)), tag.getIntOr("data", 0), false);
    }

    /** Cracks on a block that no character digs: {@code stage} 0 to 9, anything else takes them off. */
    public static CompoundTag crack(BlockPos pos, int stage) {
        CompoundTag tag = effect(CRACK);
        tag.putLong("pos", pos.asLong());
        tag.putInt("stage", stage);
        return tag;
    }

    /** A chest (or a barrel-like block with a lid) that is open on this tick; it closes when the take is over. */
    public static CompoundTag lid(BlockPos pos) {
        CompoundTag tag = effect(LID);
        tag.putLong("pos", pos.asLong());
        return tag;
    }

    public static CompoundTag lightning(double x, double y, double z) {
        CompoundTag tag = effect(LIGHTNING);
        putPosition(tag, x, y, z);
        return tag;
    }

    public static CompoundTag pickup(UUID item, int count, double x, double y, double z, boolean orb) {
        CompoundTag tag = effect(PICKUP);
        tag.store("item", UUIDUtil.CODEC, item);
        tag.putInt("count", count);
        putPosition(tag, x, y, z);
        if (orb) tag.putBoolean("orb", true);
        return tag;
    }

    /**
     * The sound of a pickup whose item never made it into a frame (made and taken on one tick, like most experience
     * orbs): there is nothing to fly to the hand, but the game would still have played this.
     */
    static @Nullable ClientboundSoundPacket pickupSound(CompoundTag tag, RandomSource random) {
        boolean orb = tag.getBooleanOr("orb", false);
        Holder<SoundEvent> sound = sound(orb ? "minecraft:entity.experience_orb.pickup" : "minecraft:entity.item.pickup");
        if (sound == null) return null;
        float spread = random.nextFloat() - random.nextFloat();
        return new ClientboundSoundPacket(sound, SoundSource.PLAYERS, tag.getDoubleOr("x", 0), tag.getDoubleOr("y", 0), tag.getDoubleOr("z", 0),
            orb ? 0.1F : 0.2F, orb ? spread * 0.35F + 0.9F : spread * 1.4F + 2.0F, random.nextLong());
    }

    public static CompoundTag crit(UUID target, boolean magic) {
        CompoundTag tag = effect(CRIT);
        tag.store("target", UUIDUtil.CODEC, target);
        tag.putBoolean("magic", magic);
        return tag;
    }

    /** The sound of this name; one no registry knows (a resource pack's) is still played by its name. */
    static @Nullable Holder<SoundEvent> sound(String name) {
        Identifier id = Identifier.tryParse(name);
        if (id == null) return null;
        return BuiltInRegistries.SOUND_EVENT.get(id).<Holder<SoundEvent>>map(holder -> holder)
            .orElseGet(() -> Holder.direct(SoundEvent.createVariableRangeEvent(id)));
    }
}
