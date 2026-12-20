package flashbackmcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Getting onto the game's threads, reading arguments, and what nearly every tool needs. */
final class Game {

    interface Call<T> {
        T get() throws Exception;
    }

    interface SceneCall<T> {
        T get(EditorState editor, EditorScene scene, long stamp) throws Exception;
    }

    /** Held by tools that move the playhead around and put it back. */
    static final ReentrantLock PLAYHEAD = new ReentrantLock();

    private Game() {}

    // ---- Threads ----

    static <T> T client(Call<T> call) throws Exception {
        return client(15_000, call);
    }

    static <T> T client(int timeoutMillis, Call<T> call) throws Exception {
        if (Flashback.isExporting()) {
            throw new ToolError("A video is being exported and the game does nothing else meanwhile. Ask export_status for the progress.");
        }
        Minecraft minecraft = Minecraft.getInstance();
        CompletableFuture<T> future = new CompletableFuture<>();
        AtomicBoolean started = new AtomicBoolean();
        Runnable task = () -> {
            if (future.isCancelled() || !started.compareAndSet(false, true)) {
                return;
            }
            try {
                future.complete(call.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        };
        minecraft.execute(task);
        long end = System.currentTimeMillis() + timeoutMillis;
        while (!future.isDone() && !started.get() && System.currentTimeMillis() < end) {
            try {
                future.get(1, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                // Leaving a world drops the tasks that still wait
                minecraft.execute(task);
            } catch (ExecutionException e) {
                break;
            }
        }
        return await(future, (int) Math.max(1, end - System.currentTimeMillis()));
    }

    static <T> T server(ReplayServer replay, Call<T> call) throws Exception {
        return await(replay.submit(supplier(call)), 60_000);
    }

    static <T> Supplier<T> supplier(Call<T> call) {
        return () -> {
            try {
                return call.get();
            } catch (Throwable t) {
                throw new CompletionException(t);
            }
        };
    }

    static <T> T await(CompletableFuture<T> future, int timeoutMillis) throws Exception {
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // Not started yet: then it must not happen later, when nobody expects it anymore
            future.cancel(false);
            throw new TimeoutException("The game didn't answer in time. It may be loading, or frozen.");
        }
    }

    private static final Queue<Runnable> IN_TICK = new ConcurrentLinkedQueue<>();

    static void register() {
        ClientTickEvents.END_CLIENT_TICK.register(minecraft -> {
            for (Runnable run; (run = IN_TICK.poll()) != null; ) {
                run.run();
            }
        });
    }

    /**
     * For opening worlds: that waits for resource packs which load in tasks of the client thread. Inside such a task
     * the others don't run, and it would wait forever.
     */
    static void inTick(Runnable run) {
        IN_TICK.add(run);
    }

    static boolean waitUntil(int timeoutMillis, BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + timeoutMillis;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                return false;
            }
            Thread.sleep(20);
        }
        return true;
    }

    /** Lets the game draw a few frames, so what was just changed can be seen. */
    static void frames(int count) throws Exception {
        for (int i = 0; i < count; i++) {
            client(() -> null);
            Thread.sleep(25);
        }
    }

    // ---- The replay ----

    static ReplayServer replay() {
        ReplayServer replay = Flashback.getReplayServer();
        if (replay == null || !Flashback.isInReplay()) {
            throw new ToolError("No replay is open. Use list_recordings or list_projects, then open_replay.");
        }
        return replay;
    }

    static EditorState editor() {
        replay();
        EditorState editor = EditorStateManager.getCurrent();
        if (editor == null) {
            throw new ToolError("The replay is still loading");
        }
        return editor;
    }

    static LocalPlayer player() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            throw new ToolError("No world is loaded");
        }
        return player;
    }

    /** On the client thread, with the editor locked. Don't call anything that locks it again. */
    static <T> T scene(boolean write, SceneCall<T> call) throws Exception {
        return client(() -> {
            EditorState editor = editor();
            long stamp = write ? editor.acquireWrite() : editor.acquireRead();
            try {
                T result = call.get(editor, editor.getCurrentScene(stamp), stamp);
                if (write) {
                    editor.markDirty();
                }
                return result;
            } finally {
                editor.release(stamp);
            }
        });
    }

    static boolean settled(ReplayServer replay) {
        return replay.jumpToTick < 0 && replay.isReadyForOverdub();
    }

    /** Jumps and waits until the world is as it was at that tick. The replay is paused after this. */
    static void seek(ReplayServer replay, int tick) throws Exception {
        tick = Math.clamp(tick, 0, replay.getTotalReplayTicks());
        int target = tick;
        replay.replayPaused = true;
        replay.goToReplayTick(target);
        if (!waitUntil(120_000, () -> settled(replay) && replay.getReplayTick() == target)) {
            throw new ToolError("The replay didn't arrive at tick " + target + ", it is at " + replay.getReplayTick());
        }
        applyKeyframes(replay);
    }

    static void applyKeyframes(ReplayServer replay) throws Exception {
        replay.forceApplyKeyframes.set(true);
        waitUntil(2_000, () -> !replay.forceApplyKeyframes.get());
        // The entities of that tick and the camera arrive with the next client ticks
        Thread.sleep(150);
        frames(2);
    }

    // ---- Arguments ----

    static boolean has(JsonObject args, String name) {
        return args.has(name) && !args.get(name).isJsonNull();
    }

    static String string(JsonObject args, String name, String otherwise) {
        return has(args, name) ? args.get(name).getAsString() : otherwise;
    }

    static String string(JsonObject args, String name) {
        if (!has(args, name) || args.get(name).getAsString().isBlank()) {
            throw new ToolError("'" + name + "' is missing");
        }
        return args.get(name).getAsString();
    }

    static int integer(JsonObject args, String name, int otherwise) {
        return has(args, name) ? (int) Math.round(args.get(name).getAsDouble()) : otherwise;
    }

    static int integer(JsonObject args, String name) {
        if (!has(args, name)) {
            throw new ToolError("'" + name + "' is missing");
        }
        return integer(args, name, 0);
    }

    static double number(JsonObject args, String name, double otherwise) {
        return has(args, name) ? args.get(name).getAsDouble() : otherwise;
    }

    static boolean bool(JsonObject args, String name, boolean otherwise) {
        return has(args, name) ? args.get(name).getAsBoolean() : otherwise;
    }

    static Vec3 vec(JsonElement element, String name) {
        if (element == null || !element.isJsonArray() || element.getAsJsonArray().size() != 3) {
            throw new ToolError("'" + name + "' has to be [x, y, z]");
        }
        JsonArray array = element.getAsJsonArray();
        return new Vec3(array.get(0).getAsDouble(), array.get(1).getAsDouble(), array.get(2).getAsDouble());
    }

    static <E extends Enum<E>> E choice(Class<E> type, String value) {
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equalsIgnoreCase(value)) {
                return constant;
            }
        }
        throw new ToolError("'" + value + "' is not one of " + Arrays.toString(type.getEnumConstants()).toLowerCase(Locale.ROOT));
    }

    static JsonArray array(double... values) {
        JsonArray array = new JsonArray();
        for (double value : values) {
            array.add(round(value));
        }
        return array;
    }

    static JsonArray array(Vec3 vec) {
        return array(vec.x, vec.y, vec.z);
    }

    static double round(double value) {
        return Double.isFinite(value) ? Math.round(value * 1000.0) / 1000.0 : 0.0;
    }

    static JsonArray strings(Iterable<String> values) {
        JsonArray array = new JsonArray();
        for (String value : values) {
            array.add(value);
        }
        return array;
    }

    static JsonObject message(String text) {
        JsonObject json = new JsonObject();
        json.addProperty("ok", true);
        json.addProperty("message", text);
        return json;
    }

    static JsonElement text(String text) {
        return new JsonPrimitive(text);
    }
}
