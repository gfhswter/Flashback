package com.moulberry.flashback.packet;

import com.moulberry.flashback.Flashback;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.ItemStack;

/**
 * A totem popped on {@code entityId} at replay tick {@code tick}: the totem that flies into their screen (roadmap 55,
 * {@code ScreenEffects}). An empty {@code stack} means the totem in their hand, like the game. {@code always} shows it
 * whatever the camera looks out of (a Studio totem action set to "always"), else only through their eyes.
 */
public record FlashbackTotemPop(int entityId, int tick, ItemStack stack, boolean always) implements CustomPacketPayload {
    public static final Type<FlashbackTotemPop> TYPE = new Type<>(Flashback.createIdentifier("totem_pop"));

    public static final StreamCodec<RegistryFriendlyByteBuf, FlashbackTotemPop> STREAM_CODEC = StreamCodec.composite(
        ByteBufCodecs.VAR_INT, FlashbackTotemPop::entityId,
        ByteBufCodecs.VAR_INT, FlashbackTotemPop::tick,
        ItemStack.OPTIONAL_STREAM_CODEC, FlashbackTotemPop::stack,
        ByteBufCodecs.BOOL, FlashbackTotemPop::always,
        FlashbackTotemPop::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
