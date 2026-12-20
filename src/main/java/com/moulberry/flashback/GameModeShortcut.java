package com.moulberry.flashback;

import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.Commands;
import net.minecraft.world.level.GameType;

/**
 * /gm 0, /gm 1, /gm 2 and /gm 3: survival, creative, adventure and spectator, in singleplayer worlds and replays.
 * Runs the normal /gamemode, so it needs the same permission and answers the same. Servers keep their own /gm.
 */
public final class GameModeShortcut {
    private GameModeShortcut() {}

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> {
            var gamemode = dispatcher.getRoot().getChild("gamemode");
            if (gamemode == null || dispatcher.getRoot().getChild("gm") != null) return;

            var gm = Commands.literal("gm").requires(gamemode.getRequirement());
            for (GameType type : GameType.values()) {
                gm.then(Commands.literal(String.valueOf(type.getId()))
                    .executes(context -> dispatcher.execute("gamemode " + type.getName(), context.getSource())));
            }
            dispatcher.register(gm);
        });
    }
}
