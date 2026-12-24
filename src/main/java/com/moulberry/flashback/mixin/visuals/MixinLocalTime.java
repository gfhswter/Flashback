package com.moulberry.flashback.mixin.visuals;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.item.properties.select.LocalTime;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The chest held in a hand or lying in a slot picks its look by the date, see {@link MixinChestRenderer}. */
@Mixin(LocalTime.class)
public class MixinLocalTime {

    @ModifyReturnValue(method = "update", at = @At("RETURN"))
    private String plainChests(String date) {
        return switch (date) {
            case "12-24", "12-25", "12-26" -> "12-27";
            default -> date;
        };
    }

}
