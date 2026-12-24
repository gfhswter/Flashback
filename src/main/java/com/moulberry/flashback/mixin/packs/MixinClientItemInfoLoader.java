package com.moulberry.flashback.mixin.packs;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.moulberry.flashback.packs.ReplayPacks;
import net.minecraft.client.resources.model.ClientItemInfoLoader;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Map;

@Mixin(ClientItemInfoLoader.class)
public class MixinClientItemInfoLoader {

    @WrapOperation(method = "lambda$scheduleLoad$0", at = @At(value = "INVOKE", target = "Lnet/minecraft/resources/FileToIdConverter;listMatchingResources(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;"))
    private static Map<Identifier, Resource> listMatchingResources(FileToIdConverter lister, ResourceManager manager, Operation<Map<Identifier, Resource>> original) {
        return ReplayPacks.withAllLooks(manager, original.call(lister, manager));
    }

}
