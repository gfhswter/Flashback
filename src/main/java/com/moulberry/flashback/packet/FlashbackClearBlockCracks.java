package com.moulberry.flashback.packet;

import com.moulberry.flashback.Flashback;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

public class FlashbackClearBlockCracks implements CustomPacketPayload {
    public static final Type<FlashbackClearBlockCracks> TYPE = new Type<>(Flashback.createIdentifier("clear_block_cracks"));
    public static final FlashbackClearBlockCracks INSTANCE = new FlashbackClearBlockCracks();

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

}
