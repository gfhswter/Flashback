package com.moulberry.flashback.mixin.packs;

import com.moulberry.flashback.packs.ReplayPacks;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(ItemModelResolver.class)
public class MixinItemModelResolver {

    @ModifyVariable(method = {"getItemModel", "getItemProperties"}, at = @At("HEAD"), argsOnly = true)
    private Identifier lookOfRecording(Identifier item) {
        return ReplayPacks.lookOf(item);
    }

}
