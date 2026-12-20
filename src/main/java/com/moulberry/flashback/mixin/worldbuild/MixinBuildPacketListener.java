package com.moulberry.flashback.mixin.worldbuild;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.worldbuild.BuildEdits;
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSignUpdatePacket;
import net.minecraft.network.protocol.game.ServerboundSwingPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.FilteredText;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.List;
import java.util.function.Consumer;

/** What a viewer of a replay changes by hand in its world stays there, as a build clip. */
@Mixin(ServerGamePacketListenerImpl.class)
public class MixinBuildPacketListener {
    @Shadow public ServerPlayer player;

    @Unique
    private void flashback$act(@Nullable Consumer<BuildEdits> before, Runnable action) {
        // Off the server's thread the method only passes itself on to it
        if (!(this.player.level().getServer() instanceof ReplayServer replay) || !replay.isSameThread()) {
            action.run();
            return;
        }
        BuildEdits edits = replay.buildEdits();
        edits.beginAction();
        try {
            if (before != null) before.accept(edits);
            action.run();
        } finally {
            edits.endAction();
        }
    }

    @WrapMethod(method = "handleUseItemOn")
    private void flashback$useItemOn(ServerboundUseItemOnPacket packet, Operation<Void> original) {
        flashback$act(edits -> edits.clicking(this.player.level(), packet.getHitResult().getBlockPos()), () -> original.call(packet));
    }

    @WrapMethod(method = "handleUseItem")
    private void flashback$useItem(ServerboundUseItemPacket packet, Operation<Void> original) {
        flashback$act(null, () -> original.call(packet));
    }

    @WrapMethod(method = "handlePlayerAction")
    private void flashback$playerAction(ServerboundPlayerActionPacket packet, Operation<Void> original) {
        flashback$act(null, () -> original.call(packet));
    }

    @WrapMethod(method = "handleAnimate")
    private void flashback$animate(ServerboundSwingPacket packet, Operation<Void> original) {
        flashback$act(null, () -> original.call(packet));
    }

    @WrapMethod(method = "handleContainerClick")
    private void flashback$containerClick(ServerboundContainerClickPacket packet, Operation<Void> original) {
        flashback$act(edits -> edits.rememberOpened(this.player.level()), () -> original.call(packet));
    }

    @WrapMethod(method = "handleContainerButtonClick")
    private void flashback$containerButton(ServerboundContainerButtonClickPacket packet, Operation<Void> original) {
        flashback$act(edits -> edits.rememberOpened(this.player.level()), () -> original.call(packet));
    }

    @WrapMethod(method = "updateSignText")
    private void flashback$signText(ServerboundSignUpdatePacket packet, List<FilteredText> lines, Operation<Void> original) {
        flashback$act(edits -> edits.clicking(this.player.level(), packet.getPos()), () -> original.call(packet, lines));
    }
}
