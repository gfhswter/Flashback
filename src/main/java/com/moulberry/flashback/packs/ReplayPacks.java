package com.moulberry.flashback.packs;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.playback.ReplayServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.server.ServerPackManager;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The resource packs of the servers a replay was recorded on. Loading one takes the game seconds, with its loading
 * screen over the picture, and a project goes from a recording with a pack to one without and back at every cut. So all
 * the packs of a project are loaded once, when it is opened, and stay until it is closed.
 * <p>
 * Packs of different servers give the same item another look: a sword here is a key there. The looks of all of them are
 * loaded side by side, and which one is drawn goes by the recording that is shown.
 */
public final class ReplayPacks {

    /** In a pop packet of the replay server: the user doesn't want server packs, take them away for real. */
    public static final UUID UNLOAD = UUID.fromString("5f1a5bac-0000-4000-8000-756e6c6f6164");

    private static final String NAMESPACE = "flashback_pack_";
    private static final String NO_PACK = "none";

    private static WeakReference<Object> replay = new WeakReference<>(null);
    /** What was asked for, by the id it was loaded under. One that couldn't be downloaded isn't asked for again. */
    private static final Map<UUID, String> ASKED = new HashMap<>();
    /** The packs of the recording that is shown, by the id in the recording, the last one on top. */
    private static final LinkedHashMap<UUID, UUID> CURRENT = new LinkedHashMap<>();

    /** The looks of the items that differ: of each pack, and without any. */
    private record Looks(@Nullable String onTop, Map<String, Identifier> byPack) {}
    private static volatile Map<Identifier, Looks> prepared = Map.of();
    private static Map<Identifier, Looks> looks = Map.of();
    private static Map<Identifier, Identifier> shown = Map.of();

    private ReplayPacks() {
    }

    private static void startOver() {
        Object server = Flashback.getReplayServer();
        if (replay.get() != server) {
            replay = new WeakReference<>(server);
            ASKED.clear();
            CURRENT.clear();
            choose();
        }
    }

    /** Only a project goes back and forth between packs. A single recording does with them what its server said. */
    private static boolean isProject() {
        ReplayServer server = Flashback.getReplayServer();
        return server != null && server.getSegments().size() > 1;
    }

    /** Whether packs are still downloaded or loaded. */
    public static boolean isLoading() {
        for (ServerPackManager.ServerPackData pack : Minecraft.getInstance().getDownloadedPackSource().manager.packs) {
            if (!pack.isRemoved() && pack.activationStatus != ServerPackManager.ActivationStatus.ACTIVE) return true;
        }
        return false;
    }

    /** @param current whether it belongs to the recording that is shown, or only to another one of the project */
    public static void push(UUID id, URL url, String hash, boolean current) {
        startOver();
        if (!isProject()) {
            var source = Minecraft.getInstance().getDownloadedPackSource();
            source.allowServerPacks();
            source.pushPack(id, url, hash);
            return;
        }
        String what = url + "#" + hash;
        UUID loaded = id;
        String asked = ASKED.get(id);
        if (asked != null && !asked.equals(what)) {
            // The server changed its pack and kept the id. Both stay
            loaded = UUID.nameUUIDFromBytes((id + what).getBytes(StandardCharsets.UTF_8));
            asked = ASKED.get(loaded);
        }
        if (asked == null) {
            ASKED.put(loaded, what);
            var source = Minecraft.getInstance().getDownloadedPackSource();
            source.allowServerPacks();
            source.pushPack(loaded, url, hash);
        }
        if (current) {
            CURRENT.remove(id);
            CURRENT.put(id, loaded);
            choose();
        }
    }

    public static void pop(@Nullable UUID id) {
        startOver();
        if (!isProject()) {
            var source = Minecraft.getInstance().getDownloadedPackSource();
            if (id == null || UNLOAD.equals(id)) source.popAll();
            else source.popPack(id);
            return;
        }
        if (UNLOAD.equals(id)) {
            ASKED.clear();
            CURRENT.clear();
            Minecraft.getInstance().getDownloadedPackSource().popAll();
        } else if (id == null) {
            CURRENT.clear();
        } else {
            CURRENT.remove(id);
        }
        choose();
    }

    /** Whether the server of the recording that is shown sent this pack. */
    public static boolean isCurrent(UUID loaded) {
        return CURRENT.containsValue(loaded);
    }

    /** Worker thread, while the game loads: adds the looks that the pack on top would hide. */
    public static Map<Identifier, Resource> withAllLooks(ResourceManager manager, Map<Identifier, Resource> files) {
        if (!Flashback.isInReplay() || !isProject()) {
            prepared = Map.of();
            return files;
        }
        Map<Identifier, Resource> all = new HashMap<>(files);
        Map<Identifier, Looks> found = new HashMap<>();
        for (Map.Entry<Identifier, Resource> entry : files.entrySet()) {
            Identifier file = entry.getKey();
            List<Resource> stack = manager.getResourceStack(file);
            if (stack.size() < 2) continue;
            String onTop = serverPack(entry.getValue());
            Map<String, Identifier> byPack = new HashMap<>();
            boolean ofServer = false;
            for (Resource resource : stack) {
                String pack = serverPack(resource);
                ofServer |= pack != null;
                // The last one of those without a server pack is the one on top of them
                Identifier look = Identifier.fromNamespaceAndPath(NAMESPACE + (pack == null ? NO_PACK : pack), "items/" + file.getNamespace() + "/" + file.getPath().substring("items/".length()));
                all.put(look, resource);
                byPack.put(pack == null ? NO_PACK : pack, idOf(look));
            }
            if (ofServer) {
                found.put(idOf(file), new Looks(onTop, Map.copyOf(byPack)));
            } else {
                byPack.values().forEach(id -> all.remove(Identifier.fromNamespaceAndPath(id.getNamespace(), "items/" + id.getPath() + ".json")));
            }
        }
        prepared = Map.copyOf(found);
        return all;
    }

    private static Identifier idOf(Identifier file) {
        String path = file.getPath();
        return Identifier.fromNamespaceAndPath(file.getNamespace(), path.substring("items/".length(), path.length() - ".json".length()));
    }

    @Nullable
    private static String serverPack(Resource resource) {
        String pack = resource.sourcePackId();
        return pack.startsWith("server/") ? pack.substring(pack.lastIndexOf('/') + 1) : null;
    }

    /** Render thread: what was loaded is used from now on. */
    public static void loaded() {
        looks = prepared;
        choose();
    }

    private static void choose() {
        if (looks.isEmpty()) {
            shown = Map.of();
            return;
        }
        Map<Identifier, Identifier> chosen = new HashMap<>();
        looks.forEach((item, look) -> {
            String pack = NO_PACK;
            for (UUID id : CURRENT.values()) {
                if (look.byPack.containsKey(id.toString())) pack = id.toString();
            }
            Identifier other = look.byPack.get(pack);
            if (other != null && !pack.equals(look.onTop == null ? NO_PACK : look.onTop)) chosen.put(item, other);
        });
        shown = chosen;
    }

    /** The look of an item in the recording that is shown. */
    public static Identifier lookOf(Identifier item) {
        Map<Identifier, Identifier> shown = ReplayPacks.shown;
        return shown.isEmpty() ? item : shown.getOrDefault(item, item);
    }

}
