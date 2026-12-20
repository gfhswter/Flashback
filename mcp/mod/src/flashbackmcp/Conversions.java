package flashbackmcp;

import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.convert.ReplayConversion;
import net.minecraft.SharedConstants;

import java.nio.file.Path;

/** Copies of recordings from older Minecraft versions for this one. The original stays as it is. */
final class Conversions {

    private static volatile Path output;

    private Conversions() {}

    static void register() {
        Bridge.add("convert_recording", Conversions::convert);
    }

    private static JsonObject convert(JsonObject args) throws Exception {
        if (Game.has(args, "recording")) {
            if (ReplayConversion.isRunning()) {
                throw new ToolError("Another recording is being converted. Call this without a recording to see how far it is.");
            }
            if (Flashback.isExporting()) {
                throw new ToolError("A video is being exported, wait until it is done");
            }
            Path input = Library.recording(Game.string(args, "recording"));
            ReplayConversion.ReplayVersion version = ReplayConversion.readVersion(input);
            if (version == null) {
                throw new ToolError("This file is damaged or not a Flashback recording");
            }
            if (version.protocol() == SharedConstants.getProtocolVersion()) {
                throw new ToolError("This recording is from this Minecraft version already");
            }
            if (!version.needsConversion()) {
                throw new ToolError("Recordings from " + version.name() + " can't be converted");
            }
            Path target = ReplayConversion.defaultOutput(input);
            Path before = Library.byId(ReplayConversion.copyId(Library.id(input)));
            if (before != null) {
                throw new ToolError("It was converted before, open " + Library.relative(before));
            }
            output = target;
            ReplayConversion.start(input, target);
        } else if (output == null) {
            return Game.message("Nothing was converted since the game started");
        }
        long end = System.currentTimeMillis() + 50_000;
        while (ReplayConversion.isRunning() && System.currentTimeMillis() < end) {
            Thread.sleep(100);
        }
        JsonObject json = new JsonObject();
        boolean running = ReplayConversion.isRunning();
        json.addProperty("running", running);
        if (running) {
            json.addProperty("percent", Math.round(ReplayConversion.progress() * 100));
            json.addProperty("note", "Call this again without a recording to wait for it");
        } else if (ReplayConversion.lastError() != null) {
            throw new ToolError("It failed: " + ReplayConversion.lastError());
        } else {
            json.addProperty("file", Library.relative(output));
            json.addProperty("warnings", ReplayConversion.lastResult().warnings().size());
        }
        return json;
    }
}
