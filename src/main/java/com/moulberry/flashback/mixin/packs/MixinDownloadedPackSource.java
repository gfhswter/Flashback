package com.moulberry.flashback.mixin.packs;

import com.moulberry.flashback.Flashback;
import net.minecraft.SharedConstants;
import net.minecraft.client.resources.server.DownloadedPackSource;
import net.minecraft.client.resources.server.PackReloadConfig;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.util.List;
import java.util.Optional;

@Mixin(DownloadedPackSource.class)
public class MixinDownloadedPackSource {

    /** The game gives up all packs when it can't read one: an address that is no longer a pack often answers with a web page. */
    @ModifyVariable(method = "loadRequestedPacks", at = @At("HEAD"), argsOnly = true)
    private List<PackReloadConfig.IdAndPath> onlyReadable(List<PackReloadConfig.IdAndPath> packs) {
        if (!Flashback.isInReplay() || packs.size() < 2) return packs;
        return packs.stream().filter(pack -> {
            PackLocationInfo info = new PackLocationInfo("server/" + pack.id(), Component.empty(), PackSource.SERVER, Optional.empty());
            boolean readable = Pack.readPackMetadata(info, new FilePackResources.FileResourcesSupplier(pack.path()),
                SharedConstants.getCurrentVersion().packVersion(PackType.CLIENT_RESOURCES), PackType.CLIENT_RESOURCES) != null;
            if (!readable) Flashback.LOGGER.warn("Server resource pack {} can't be read, the others are loaded without it", pack.path());
            return readable;
        }).toList();
    }

}
