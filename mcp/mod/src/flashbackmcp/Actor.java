package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.InputConstants;
import com.moulberry.flashback.Flashback;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Plays the player's character from a list of steps: for takes, and for recordings in a normal world. */
final class Actor {

    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static volatile boolean stop;

    private Actor() {}

    static void register() {
        Bridge.add("perform", Actor::perform);
    }

    private interface Step {
        /** Called again and again on the client thread, until it says that the step is over. */
        boolean tick(Minecraft minecraft, LocalPlayer player, Options keys, long millis);
    }

    private static JsonObject perform(JsonObject args) throws Exception {
        if (Game.bool(args, "stop", false)) {
            stop = true;
            return Game.message("The character stops");
        }
        if (!Game.has(args, "steps") || !args.get("steps").isJsonArray()) {
            throw new ToolError("'steps' has to be a list");
        }
        JsonArray list = args.getAsJsonArray("steps");
        List<Step> steps = new ArrayList<>();
        for (JsonElement element : list) {
            steps.add(step(element.getAsJsonObject()));
        }
        if (!BUSY.compareAndSet(false, true)) {
            throw new ToolError("The character is performing already. Send stop first.");
        }
        stop = false;
        int done = 0;
        boolean pauses = Minecraft.getInstance().options.pauseOnLostFocus;
        long end = System.currentTimeMillis() + 240_000;
        try {
            Game.client(() -> {
                Game.player();
                if (Flashback.isInReplay()) {
                    throw new ToolError("This is a replay, nobody is played here. Record a take with the overdub tool, or go into a world.");
                }
                LocalPlayer walker = Game.player();
                if (walker.getAbilities().flying && !walker.isSpectator()) {
                    // In creative the character may hang in the air, and slides past every goal
                    walker.getAbilities().flying = false;
                    walker.onUpdateAbilities();
                }
                // The user is probably looking at Claude and not at the game
                Minecraft.getInstance().options.pauseOnLostFocus = false;
                if (Minecraft.getInstance().gui.screen() instanceof PauseScreen) {
                    Minecraft.getInstance().gui.setScreen(null);
                }
                return null;
            });
            for (Step step : steps) {
                long start = System.currentTimeMillis();
                int before = done;
                while (!stop && !Game.client(() -> {
                    Minecraft minecraft = Minecraft.getInstance();
                    LocalPlayer player = minecraft.player;
                    if (player == null || Flashback.isInReplay()) {
                        throw new ToolError("The take is over, " + before + " of " + steps.size()
                            + " steps were done. It ends by itself when the clip has a length; 0 is without an end.");
                    }
                    release(minecraft.options);
                    return step.tick(minecraft, player, minecraft.options, System.currentTimeMillis() - start);
                })) {
                    if (System.currentTimeMillis() > end) {
                        throw new ToolError("Stopped at step " + done + ", performing can take 4 minutes at most");
                    }
                    Thread.sleep(15);
                }
                if (stop) {
                    break;
                }
                done++;
            }
        } finally {
            Minecraft.getInstance().options.pauseOnLostFocus = pauses;
            BUSY.set(false);
            if (!Flashback.isExporting()) {
                Game.client(() -> {
                    release(Minecraft.getInstance().options);
                    return null;
                });
            }
        }
        JsonObject json = new JsonObject();
        json.addProperty("steps_done", done);
        json.addProperty("steps", steps.size());
        json.add("character", Game.client(Cameras::pose));
        return json;
    }

    private static void release(Options keys) {
        for (KeyMapping key : new KeyMapping[]{keys.keyUp, keys.keyDown, keys.keyLeft, keys.keyRight, keys.keyJump, keys.keyShift, keys.keySprint, keys.keyUse, keys.keyAttack}) {
            key.setDown(false);
        }
    }

    private static void press(KeyMapping key) {
        KeyMapping.click(InputConstants.getKey(key.saveString()));
    }

    private static long turned;

    /** Turns like a hand with a mouse does: fast at first, then slower, as fast at any frame rate. True when it looks there. */
    private static boolean turn(LocalPlayer player, float yaw, float pitch) {
        long now = System.nanoTime();
        double seconds = Math.clamp((now - turned) / 1.0e9, 0.001, 0.1);
        turned = now;
        float part = (float) (1.0 - Math.exp(-12.0 * seconds));
        float most = (float) (720.0 * seconds);
        float byYaw = Mth.wrapDegrees(yaw - player.getYRot());
        float byPitch = pitch - player.getXRot();
        player.setYRot(player.getYRot() + Math.clamp(byYaw * part, -most, most));
        player.setXRot(Math.clamp(player.getXRot() + Math.clamp(byPitch * part, -most, most), -90.0f, 90.0f));
        return Math.abs(byYaw) < 1.5f && Math.abs(byPitch) < 1.5f;
    }

    private static Vec3 place(JsonElement target, boolean feet) {
        if (feet && !target.isJsonArray()) {
            return Entities.find(target.getAsString()).position();
        }
        return Cameras.target(target);
    }

    private static Step step(JsonObject json) {
        String name = Game.string(json, "do");
        long millis = Game.integer(json, "ticks", 0) * 50L;
        boolean sneak = Game.bool(json, "sneak", false);
        switch (name) {
            case "walk", "run" -> {
                if (!json.has("to")) {
                    throw new ToolError("'to' is missing");
                }
                double near = Game.number(json, "distance", json.get("to").isJsonArray() ? 0.4 : 2.5);
                double[] best = {Double.MAX_VALUE, 0};
                return (minecraft, player, keys, passed) -> {
                    Vec3 to = place(json.get("to"), true);
                    double dx = to.x - player.getX();
                    double dz = to.z - player.getZ();
                    if (dx * dx + dz * dz <= near * near) {
                        return true;
                    }
                    double away = Math.sqrt(dx * dx + dz * dz);
                    if (away < best[0] - 0.3) {
                        best[0] = away;
                        best[1] = passed;
                    }
                    if (passed - best[1] > 6_000) {
                        throw new ToolError("The character is stuck on the way to " + json.get("to") + ", at " + Game.array(player.position())
                            + ". Look at the blocks there and go around in several steps.");
                    }
                    float[] angles = Cameras.angles(player.getEyePosition(), to.add(0, player.getEyeHeight(), 0));
                    turn(player, angles[0], Math.clamp(angles[1], -35.0f, 35.0f));
                    // Turns on the spot when it has to go another way. Close to the goal it has to aim better, or it runs circles around it
                    keys.keyUp.setDown(Math.abs(Mth.wrapDegrees(angles[0] - player.getYRot())) < (away < 4.0 ? 15.0f : 60.0f));
                    keys.keySprint.setDown(name.equals("run") && away > 2.5);
                    if (away <= 2.5 && near < 2.5) {
                        player.setSprinting(false);
                    }
                    keys.keyShift.setDown(sneak);
                    keys.keyJump.setDown(player.horizontalCollision && player.onGround() || player.isInWater() || Game.bool(json, "jumping", false));
                    return false;
                };
            }
            case "look" -> {
                if (!json.has("at")) {
                    throw new ToolError("'at' is missing");
                }
                return (minecraft, player, keys, passed) -> {
                    float[] angles = Cameras.angles(player.getEyePosition(), place(json.get("at"), false));
                    keys.keyShift.setDown(sneak);
                    boolean there = turn(player, angles[0], angles[1]);
                    // With ticks it keeps following somebody that long
                    return millis > 0 ? passed >= millis : there || passed > 4_000;
                };
            }
            case "wait" -> {
                return (minecraft, player, keys, passed) -> {
                    keys.keyShift.setDown(sneak);
                    return passed >= Math.max(50, millis);
                };
            }
            case "jump" -> {
                return (minecraft, player, keys, passed) -> {
                    keys.keyJump.setDown(passed < 120);
                    return passed >= Math.max(600, millis);
                };
            }
            case "attack", "use" -> {
                boolean[] clicked = new boolean[1];
                return (minecraft, player, keys, passed) -> {
                    KeyMapping key = name.equals("attack") ? keys.keyAttack : keys.keyUse;
                    if (!clicked[0]) {
                        clicked[0] = true;
                        press(key);
                    }
                    keys.keyShift.setDown(sneak);
                    // Held down for eating, drawing a bow, breaking a block
                    key.setDown(millis > 0);
                    return passed >= Math.max(250, millis);
                };
            }
            case "slot" -> {
                int slot = Game.integer(json, "slot");
                if (slot < 1 || slot > 9) {
                    throw new ToolError("'slot' has to be 1 to 9");
                }
                return (minecraft, player, keys, passed) -> {
                    player.getInventory().setSelectedSlot(slot - 1);
                    return passed >= 100;
                };
            }
            case "drop" -> {
                boolean[] clicked = new boolean[1];
                return (minecraft, player, keys, passed) -> {
                    if (!clicked[0]) {
                        clicked[0] = true;
                        press(keys.keyDrop);
                    }
                    return passed >= 200;
                };
            }
            case "say" -> {
                String text = Game.string(json, "text");
                boolean[] said = new boolean[1];
                return (minecraft, player, keys, passed) -> {
                    if (minecraft.getSingleplayerServer() == null) {
                        throw new ToolError("On a server only the user writes in the chat");
                    }
                    if (!said[0]) {
                        said[0] = true;
                        player.connection.sendChat(text);
                    }
                    return passed >= 50;
                };
            }
            default -> throw new ToolError("Unknown step '" + name + "'. There are walk, run, look, wait, jump, attack, use, slot, drop and say.");
        }
    }
}
