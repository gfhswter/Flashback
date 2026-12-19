package com.moulberry.flashback.skins;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.NativeImage;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ReplayUI;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.texture.DynamicTexture;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * Flashback 3.0: a library of skin PNGs stored in {@code <game dir>/flashback/skins}. Every subfolder is a category,
 * PNGs directly in the root (and skins added from the editor) go to the "Moje" category.
 */
public class SkinLibrary {

    public static final String OWN_CATEGORY = "Moje";
    private static final int HEAD_SIZE = 8;

    public static class Entry {
        public final String name;
        public final String category;
        public final Path path;
        private final String searchKey;

        private DynamicTexture headTexture = null;
        private boolean headFailed = false;

        Entry(String name, String category, Path path) {
            this.name = name;
            this.category = category;
            this.path = path;
            this.searchKey = (name + " " + category).toLowerCase(Locale.ROOT);
        }

        public boolean matches(String searchLower) {
            return searchLower.isEmpty() || this.searchKey.contains(searchLower);
        }

        public boolean hasHeadTexture() {
            return this.headTexture != null || this.headFailed;
        }

        /**
         * @return the ImGui texture id of the head icon, or 0 if it isn't loaded (yet)
         */
        public long getHeadTextureId() {
            if (this.headTexture == null || ReplayUI.imguiRenderer == null) {
                return 0;
            }
            long id = ReplayUI.imguiRenderer.getTextureId(this.headTexture.getTextureView());
            ReplayUI.imguiRenderer.setSampleNearest(id);
            return id;
        }

        void loadHead() {
            if (this.hasHeadTexture()) {
                return;
            }
            try (InputStream inputStream = Files.newInputStream(this.path); NativeImage skin = NativeImage.read(inputStream)) {
                this.headTexture = new DynamicTexture(() -> "flashback skin head", createHead(skin));
            } catch (Exception e) {
                Flashback.LOGGER.warn("Unable to load skin head for {}", this.path, e);
                this.headFailed = true;
            }
        }

        void close() {
            if (this.headTexture != null) {
                this.headTexture.close();
                this.headTexture = null;
            }
        }
    }

    private static List<Entry> entries = new ArrayList<>();
    private static List<String> categories = new ArrayList<>();
    private static boolean loaded = false;

    public static Path getFolder() {
        return FabricLoader.getInstance().getGameDir().resolve("flashback").resolve("skins");
    }

    public static List<Entry> getEntries() {
        if (!loaded) {
            reload();
        }
        return entries;
    }

    /** A made-up id of a library skin, for what can wear either a recorded player's skin or one from here. */
    public static java.util.UUID sourceOf(Entry entry) {
        return java.util.UUID.nameUUIDFromBytes(("flashback-skin:" + entry.category + "/" + entry.name).getBytes(StandardCharsets.UTF_8));
    }

    /** The library skin behind {@link #sourceOf}, null for any other id. */
    public static com.moulberry.flashback.FilePlayerSkin bySource(java.util.UUID source) {
        if (source == null) {
            return null;
        }
        for (Entry entry : getEntries()) {
            if (sourceOf(entry).equals(source)) {
                return new com.moulberry.flashback.FilePlayerSkin(entry.path.toString());
            }
        }
        return null;
    }

    /** The id of the library skin this character wears in the project, null when it wears none. */
    public static java.util.UUID appliedSource(com.moulberry.flashback.state.EditorState editor, java.util.UUID entity) {
        com.moulberry.flashback.FilePlayerSkin skin = editor.skinOverrideFromFile.get(entity);
        if (skin == null) {
            return null;
        }
        Path path = Path.of(skin.getPath()).toAbsolutePath().normalize();
        for (Entry entry : getEntries()) {
            if (entry.path.toAbsolutePath().normalize().equals(path)) {
                return sourceOf(entry);
            }
        }
        return null;
    }

    public static List<String> getCategories() {
        if (!loaded) {
            reload();
        }
        return categories;
    }

    public static void reload() {
        loaded = true;
        for (Entry entry : entries) {
            entry.close();
        }

        List<Entry> newEntries = new ArrayList<>();
        List<String> newCategories = new ArrayList<>();
        Path folder = getFolder();

        try {
            Files.createDirectories(folder);
            try (Stream<Path> stream = Files.list(folder)) {
                List<Path> children = new ArrayList<>(stream.toList());
                Collections.sort(children);
                List<Entry> ownEntries = new ArrayList<>();
                for (Path child : children) {
                    if (Files.isDirectory(child)) {
                        String category = child.getFileName().toString();
                        List<Entry> inCategory = OWN_CATEGORY.equalsIgnoreCase(category) ? ownEntries : new ArrayList<>();
                        addPngs(child, OWN_CATEGORY.equalsIgnoreCase(category) ? OWN_CATEGORY : category, inCategory);
                        if (inCategory != ownEntries && !inCategory.isEmpty()) {
                            newCategories.add(category);
                            newEntries.addAll(inCategory);
                        }
                    } else if (isPng(child)) {
                        ownEntries.add(new Entry(stripExtension(child), OWN_CATEGORY, child));
                    }
                }
                if (!ownEntries.isEmpty()) {
                    newCategories.add(OWN_CATEGORY);
                    newEntries.addAll(ownEntries);
                }
            }
        } catch (IOException e) {
            Flashback.LOGGER.error("Unable to read skin library", e);
        }

        entries = newEntries;
        categories = newCategories;
    }

    private static void addPngs(Path folder, String category, List<Entry> into) throws IOException {
        try (Stream<Path> stream = Files.list(folder)) {
            stream.filter(SkinLibrary::isPng).sorted().forEach(path -> into.add(new Entry(stripExtension(path), category, path)));
        }
    }

    /**
     * Loads a few head icons per frame so opening a big library doesn't freeze the game.
     */
    public static void loadHeads(List<Entry> visible, int budget) {
        for (Entry entry : visible) {
            if (budget <= 0) {
                return;
            }
            if (!entry.hasHeadTexture()) {
                entry.loadHead();
                budget -= 1;
            }
        }
    }

    public static Path addFromFile(Path source) throws IOException {
        Path ownFolder = getFolder().resolve(OWN_CATEGORY);
        Files.createDirectories(ownFolder);
        try (InputStream inputStream = Files.newInputStream(source); NativeImage image = NativeImage.read(inputStream)) {
            checkSkinSize(image);
        }
        Path target = uniquePath(ownFolder, stripExtension(source));
        Files.copy(source, target);
        reload();
        return target;
    }

    /**
     * Downloads the current skin of a Minecraft account into the "Moje" category
     */
    public static CompletableFuture<Path> addFromPlayerName(String playerName) {
        String name = playerName.trim();
        return CompletableFuture.supplyAsync(() -> {
            if (!name.matches("[A-Za-z0-9_]{1,16}")) {
                throw new IllegalArgumentException("Invalid player name");
            }
            try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
                String profileJson = get(client, "https://api.mojang.com/users/profiles/minecraft/" + name);
                JsonObject profile = JsonParser.parseString(profileJson).getAsJsonObject();
                String id = profile.get("id").getAsString();
                String exactName = profile.has("name") ? profile.get("name").getAsString() : name;

                String sessionJson = get(client, "https://sessionserver.mojang.com/session/minecraft/profile/" + id);
                JsonObject session = JsonParser.parseString(sessionJson).getAsJsonObject();
                String texturesBase64 = session.getAsJsonArray("properties").get(0).getAsJsonObject().get("value").getAsString();
                JsonObject textures = JsonParser.parseString(new String(Base64.getDecoder().decode(texturesBase64), StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonObject("textures");
                if (textures == null || !textures.has("SKIN")) {
                    throw new IllegalStateException("Player has no custom skin");
                }
                String skinUrl = textures.getAsJsonObject("SKIN").get("url").getAsString().replace("http://", "https://");

                HttpResponse<byte[]> skinResponse = client.send(HttpRequest.newBuilder(URI.create(skinUrl)).timeout(Duration.ofSeconds(15)).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
                if (skinResponse.statusCode() != 200) {
                    throw new IOException("Skin download failed: HTTP " + skinResponse.statusCode());
                }
                byte[] bytes = skinResponse.body();
                try (NativeImage image = NativeImage.read(bytes)) {
                    checkSkinSize(image);
                }

                Path ownFolder = getFolder().resolve(OWN_CATEGORY);
                Files.createDirectories(ownFolder);
                Path target = ownFolder.resolve(exactName + ".png");
                Files.write(target, bytes);
                return target;
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static String get(HttpClient client, String url) throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).build(),
            HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 404 || response.statusCode() == 204) {
            throw new IllegalArgumentException("No player with that name");
        }
        if (response.statusCode() != 200) {
            throw new IOException("HTTP " + response.statusCode());
        }
        return response.body();
    }

    private static void checkSkinSize(NativeImage image) {
        int w = image.getWidth();
        int h = image.getHeight();
        if (w < 64 || w % 64 != 0 || (h != w && h != w / 2)) {
            throw new IllegalArgumentException("Not a Minecraft skin (" + w + "x" + h + ")");
        }
    }

    /**
     * Face (8,8) with the hat layer (40,8) on top, as an 8x8 image
     */
    static NativeImage createHead(NativeImage skin) {
        int scale = Math.max(1, skin.getWidth() / 64);
        NativeImage head = new NativeImage(HEAD_SIZE, HEAD_SIZE, true);
        for (int y = 0; y < HEAD_SIZE; y++) {
            for (int x = 0; x < HEAD_SIZE; x++) {
                int face = skin.getPixel((8 + x) * scale, (8 + y) * scale) | 0xFF000000;
                int hat = skin.getPixel((40 + x) * scale, (8 + y) * scale);
                int hatAlpha = (hat >>> 24) & 0xFF;
                head.setPixel(x, y, hatAlpha >= 128 ? (hat | 0xFF000000) : face);
            }
        }
        return head;
    }

    private static boolean isPng(Path path) {
        return Files.isRegularFile(path) && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png");
    }

    private static String stripExtension(Path path) {
        String fileName = path.getFileName().toString();
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    private static Path uniquePath(Path folder, String baseName) {
        Path path = folder.resolve(baseName + ".png");
        int index = 2;
        while (Files.exists(path)) {
            path = folder.resolve(baseName + " " + index + ".png");
            index += 1;
        }
        return path;
    }

}
