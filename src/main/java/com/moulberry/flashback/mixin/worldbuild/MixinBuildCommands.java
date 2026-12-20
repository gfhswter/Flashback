package com.moulberry.flashback.mixin.worldbuild;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.brigadier.ParseResults;
import com.moulberry.flashback.playback.ReplayServer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;

/** What a command changes in a replay's world stays there, as a build clip. */
@Mixin(Commands.class)
public class MixinBuildCommands {
    @WrapMethod(method = "performCommand")
    private void flashback$performCommand(ParseResults<CommandSourceStack> command, String text, Operation<Void> original) {
        if (!(command.getContext().getSource().getServer() instanceof ReplayServer replay) || !replay.isSameThread()) {
            original.call(command, text);
            return;
        }
        replay.buildEdits().beginAction();
        try {
            original.call(command, text);
        } finally {
            replay.buildEdits().endAction();
        }
    }
}
