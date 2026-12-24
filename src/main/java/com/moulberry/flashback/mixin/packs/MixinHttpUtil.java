package com.moulberry.flashback.mixin.packs;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.moulberry.flashback.Flashback;
import net.minecraft.util.HttpUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.net.URLConnection;

@Mixin(HttpUtil.class)
public class MixinHttpUtil {

    /** The server of an old recording may be gone without saying so, and all packs wait for the one that never comes. */
    @ModifyExpressionValue(method = "downloadFile", at = @At(value = "INVOKE", target = "Ljava/net/URL;openConnection(Ljava/net/Proxy;)Ljava/net/URLConnection;"))
    private static URLConnection notForever(URLConnection connection) {
        if (Flashback.isInReplay()) {
            connection.setConnectTimeout(5_000);
            connection.setReadTimeout(20_000);
        }
        return connection;
    }

}
