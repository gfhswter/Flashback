package com.moulberry.flashback.worldbuild;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.List;

/** What one edit changed in a build clip: undo steps keep this and not the whole clip. */
public record BuildDelta(BuildBlocks set, List<BuildBlocks.Change> removed) {
    static BuildDelta of(List<BuildBlocks.Change> changes) {
        return new BuildDelta(BuildBlocks.EMPTY.with(changes.stream().filter(change -> change.state() != null).toList()),
            changes.stream().filter(change -> change.state() == null).toList());
    }

    public BuildBlocks applyTo(BuildBlocks blocks) {
        return blocks.with(this.removed).with(this.set);
    }

    public JsonObject save() {
        JsonObject json = new JsonObject();
        if (!this.set.isEmpty()) json.add("set", this.set.save());
        JsonObject removed = new JsonObject();
        for (BuildBlocks.Change change : this.removed) {
            if (!removed.has(change.dimension())) removed.add(change.dimension(), new JsonArray());
            removed.getAsJsonArray(change.dimension()).add(change.pos());
        }
        if (!removed.isEmpty()) json.add("removed", removed);
        return json;
    }

    public static BuildDelta load(JsonObject json) {
        List<BuildBlocks.Change> removed = new ArrayList<>();
        if (json.has("removed")) {
            for (var dimension : json.getAsJsonObject("removed").entrySet()) {
                for (var pos : dimension.getValue().getAsJsonArray()) removed.add(new BuildBlocks.Change(dimension.getKey(), pos.getAsLong(), null, null, false));
            }
        }
        return new BuildDelta(json.has("set") ? BuildBlocks.load(json.getAsJsonObject("set")) : BuildBlocks.EMPTY, removed);
    }
}
