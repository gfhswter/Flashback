package flashbackmcp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.Minecraft;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;

/**
 * A small HTTP server for the MCP server next to it. Only reachable from this computer, and only with the token from
 * a file in the user's home folder. Web pages are refused: they send an Origin header.
 */
public final class Bridge {

    public interface Tool {
        JsonElement call(JsonObject args) throws Exception;
    }

    private static final int MAX_REQUEST_BYTES = 16 * 1024 * 1024;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeSpecialFloatingPointValues().create();
    private static final Map<String, Tool> TOOLS = new TreeMap<>();
    private static String token;

    private Bridge() {}

    static void start() throws IOException {
        // One group that doesn't fit the installed Flashback must not take the others down
        register("basics", Basics::register);
        register("timeline", Timeline::register);
        register("cuts", Cuts::register);
        register("camera", Cameras::register);
        register("entities", Entities::register);
        register("world", WorldEdits::register);
        register("library", Library::register);
        register("export", Exports::register);
        register("recording", Recordings::register);
        register("actor", Actor::register);
        register("scenes", Scenes::register);
        register("conversions", Conversions::register);
        register("review", Review::register);
        TOOLS.put("list_tools", args -> GSON.toJsonTree(TOOLS.keySet()));

        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        token = HexFormat.of().formatHex(random);

        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), 0), 16);
        server.createContext("/call", Bridge::handle);
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "Flashback MCP");
            thread.setDaemon(true);
            return thread;
        }));
        // The listening thread takes over "daemon" from the thread that starts it. Otherwise it keeps the game alive
        // after quitting, until the shutdown watchdog kills it with a crash report.
        Thread starter = new Thread(server::start, "Flashback MCP start");
        starter.setDaemon(true);
        starter.start();
        try {
            starter.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        Path file = writeDiscoveryFile(server.getAddress().getPort());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                Files.deleteIfExists(file);
            } catch (IOException ignored) {}
        }));
        FlashbackMcp.LOGGER.info("MCP bridge on 127.0.0.1:{} with {} tools", server.getAddress().getPort(), TOOLS.size());
    }

    private static void register(String group, Runnable registration) {
        try {
            registration.run();
        } catch (Throwable t) {
            FlashbackMcp.LOGGER.error("The {} tools don't work with this version of Flashback", group, t);
        }
    }

    static void add(String name, Tool tool) {
        TOOLS.put(name, tool);
    }

    private static Path writeDiscoveryFile(int port) throws IOException {
        long pid = ProcessHandle.current().pid();
        JsonObject json = new JsonObject();
        json.addProperty("port", port);
        json.addProperty("token", token);
        json.addProperty("pid", pid);
        json.addProperty("gameDir", Minecraft.getInstance().gameDirectory.toPath().toAbsolutePath().normalize().toString());
        json.addProperty("started", System.currentTimeMillis());

        Path folder = Path.of(System.getProperty("flashbackmcp.dir", Path.of(System.getProperty("user.home"), ".flashback-mcp").toString()));
        Files.createDirectories(folder);
        Path file = folder.resolve(pid + ".json");
        Path temporary = folder.resolve(pid + ".tmp");
        Files.writeString(temporary, GSON.toJson(json));
        Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        return file;
    }

    private static void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            boolean allowed = auth != null && MessageDigest.isEqual(auth.getBytes(StandardCharsets.UTF_8),
                ("Bearer " + token).getBytes(StandardCharsets.UTF_8));
            if (!allowed || exchange.getRequestHeaders().containsKey("Origin") || !"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            byte[] body = exchange.getRequestBody().readNBytes(MAX_REQUEST_BYTES + 1);
            JsonObject answer = body.length > MAX_REQUEST_BYTES ? error("The request is too large") : call(new String(body, StandardCharsets.UTF_8));
            byte[] bytes = GSON.toJson(answer).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    private static JsonObject call(String body) {
        String method = "?";
        try {
            JsonObject request = JsonParser.parseString(body).getAsJsonObject();
            method = request.get("method").getAsString();
            Tool tool = TOOLS.get(method);
            if (tool == null) {
                return error("The installed mod has no tool '" + method + "'. The mod and the MCP server may be of different versions.");
            }
            JsonObject args = request.has("params") && request.get("params").isJsonObject() ? request.getAsJsonObject("params") : new JsonObject();
            JsonObject answer = new JsonObject();
            answer.add("result", tool.call(args));
            return answer;
        } catch (Throwable t) {
            Throwable cause = t;
            while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
                cause = cause.getCause();
            }
            if (cause instanceof ToolError) {
                return error(cause.getMessage());
            }
            if (cause instanceof TimeoutException) {
                return error(cause.getMessage() != null ? cause.getMessage() : "The game didn't answer in time");
            }
            FlashbackMcp.LOGGER.error("MCP tool {} failed", method, cause);
            return error(cause instanceof LinkageError
                ? "This tool doesn't fit the installed version of Flashback: " + cause
                : cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    private static JsonObject error(String message) {
        JsonObject answer = new JsonObject();
        answer.addProperty("error", message);
        return answer;
    }
}
