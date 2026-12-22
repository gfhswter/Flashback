package com.moulberry.flashback.mixin.playback;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;
import java.util.Map;

@Mixin(MapItemSavedData.class)
public interface AccessorMapItemSavedData {

    @Accessor("carriedBy")
    List<MapItemSavedData.HoldingPlayer> flashback$getCarriedBy();

    @Accessor("carriedByPlayers")
    Map<Player, MapItemSavedData.HoldingPlayer> flashback$getCarriedByPlayers();

}
