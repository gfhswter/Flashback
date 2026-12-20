package com.moulberry.flashback.mixin.ui;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.scene.LiveScene;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lost the fight in a take (roadmap 31): the death screen also offers "Jeszcze raz", which saves this attempt and
 * records the take again from the same tick with the same character, like the retake key.
 */
@Mixin(DeathScreen.class)
public abstract class MixinDeathScreen extends Screen {

    protected MixinDeathScreen(Component component) {
        super(component);
    }

    @Inject(method = "init", at = @At("TAIL"))
    public void addTryAgain(CallbackInfo ci) {
        if (LiveScene.phase() == LiveScene.Phase.ROLLING) {
            this.addRenderableWidget(Button.builder(Component.translatable("flashback.scene.button.retake", Flashback.retakeOverdubKeyBind.getTranslatedKeyMessage()),
                button -> LiveScene.retake()).bounds(this.width / 2 - 100, this.height / 4 + 120, 200, 20).build());
            return;
        }
        if (!OverdubSession.isRecording()) return;
        this.addRenderableWidget(Button.builder(Component.translatable("flashback.overdub.again.death"), button -> {
            Minecraft.getInstance().gui.setScreen(null);
            OverdubSession.retake();
        }).bounds(this.width / 2 - 100, this.height / 4 + 120, 200, 20).build());
    }
}
