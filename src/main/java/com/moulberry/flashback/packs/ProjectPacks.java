package com.moulberry.flashback.packs;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.action.ActionConfigurationPacket;
import com.moulberry.flashback.action.ActionGamePacket;
import com.moulberry.flashback.io.ReplayReader;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

/** Finds the resource packs that servers sent in a recording, without playing it. */
public final class ProjectPacks {

    public record Sent(java.util.UUID id, String url, String hash) {}

    private static final ByteBuf HTTP = Unpooled.unreleasableBuffer(Unpooled.wrappedBuffer("http".getBytes(StandardCharsets.US_ASCII)));
    /** A pack packet is an address and a number. Whatever is longer (a chunk, a tab list) is not one. */
    private static final int MOST_BYTES = 2048;

    private ProjectPacks() {
    }

    public static Set<Sent> in(Path chunk, RegistryAccess registries, StreamCodec<ByteBuf, ? extends Packet<?>> configuration,
                               StreamCodec<ByteBuf, ? extends Packet<?>> game) {
        Set<Sent> found = new LinkedHashSet<>();
        try {
            ReplayReader reader = new ReplayReader(Unpooled.wrappedBuffer(Files.readAllBytes(chunk)), registries);
            reader.forEachAction((name, data) -> {
                if (data.readableBytes() > MOST_BYTES) return;
                boolean config = name.equals(ActionConfigurationPacket.INSTANCE.name());
                if (!config && !name.equals(ActionGamePacket.INSTANCE.name())) return;
                if (ByteBufUtil.indexOf(HTTP.duplicate(), data) < 0) return;
                try {
                    if ((config ? configuration : game).decode(new RegistryFriendlyByteBuf(data.duplicate(), registries)) instanceof ClientboundResourcePackPushPacket push) {
                        found.add(new Sent(push.id(), push.url(), push.hash()));
                    }
                } catch (Exception ignored) {
                    // A packet of the recording's own registries, or of another version. Not a pack
                }
            });
        } catch (Exception | OutOfMemoryError e) {
            Flashback.LOGGER.warn("Couldn't look for resource packs in {}", chunk, e);
        }
        return found;
    }

}
