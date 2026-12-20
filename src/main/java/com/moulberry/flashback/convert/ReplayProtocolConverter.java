package com.moulberry.flashback.convert;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.viaversion.viaversion.api.Via;
import com.viaversion.viaversion.api.connection.ProtocolInfo;
import com.viaversion.viaversion.api.protocol.ProtocolPathEntry;
import com.viaversion.viaversion.api.protocol.ProtocolPipeline;
import com.viaversion.viaversion.api.protocol.packet.Direction;
import com.viaversion.viaversion.api.protocol.packet.PacketWrapper;
import com.viaversion.viaversion.api.protocol.packet.State;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.viaversion.viaversion.connection.UserConnectionImpl;
import com.viaversion.viaversion.exception.CancelException;
import com.viaversion.viaversion.protocol.ProtocolPipelineImpl;
import com.viaversion.viaversion.protocols.v26_1to26_2.Protocol26_1To26_2;
import com.viaversion.viaversion.protocols.v26_1to26_2.storage.ProtocolStorables26_2;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.ChannelFuture;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Rewrites a Flashback replay recorded on an older Minecraft version (e.g. 1.21.10, protocol 773) into a copy for
 * this version. The recorded packets go through ViaVersion exactly as if an old server talked to a new client.
 * <p>
 * Every {@code cN.flashback} file gets its own ViaVersion connection: its snapshot holds the whole state (registries,
 * tags, login, entities), the same way a seek starts from it. Cached chunks ({@code level_chunk_caches}) are
 * converted the first time the stream uses them, with the dimension that is current there.
 */
public final class ReplayProtocolConverter {

    public static final int MAGIC = 0xD780E884;
    /** Flashback exists since 1.20.4; older packet layouts were never recorded by it. */
    public static final int FIRST_SOURCE_PROTOCOL = 765;
    public static final int CHUNK_CACHE_SIZE = 10000;

    static final String GAME_PACKET = "flashback:action/game_packet";
    static final String CONFIGURATION_PACKET = "flashback:action/configuration_packet";
    static final String LEVEL_CHUNK_CACHED = "flashback:action/level_chunk_cached";
    static final String MOVE_ENTITIES = "flashback:action/move_entities";
    static final String NEXT_TICK = "flashback:action/next_tick";

    /** 26.2 no longer accepts entity id 0; ViaVersion swaps it for a negative id, kept the same in every file here. */
    static final int ZERO_ENTITY_ID = -1_000_000_007;

    /** update_tags in 26.2 (packets.json of the data generator). */
    private static final int UPDATE_TAGS_CONFIGURATION = 13;
    private static final int UPDATE_TAGS_PLAY = 134;
    /** Registries 26.2 no longer has, whose tags ViaVersion leaves in; a player without the skip would stop on them. */
    private static final Set<String> REMOVED_TAG_REGISTRIES = Set.of("minecraft:schedule", "schedule");

    private static final Pattern CHUNK_NAME = Pattern.compile("c(\\d+)\\.flashback");
    private static final Pattern CACHE_NAME = Pattern.compile("level_chunk_caches/(\\d+)");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public interface Progress {
        void update(float fraction, String stage);
    }

    public record Target(int protocol, int dataVersion, String versionName) {
    }

    public record Result(Path output, int sourceProtocol, int targetProtocol, long packets, long dropped, long added,
                         int chunks, int failedChunks, List<String> warnings) {
    }

    private ReplayProtocolConverter() {
    }

    /** Whether ViaVersion knows both versions and the replay is older (newer replays cannot be downgraded here). */
    public static boolean canConvert(int sourceProtocol, int targetProtocol) {
        return sourceProtocol >= FIRST_SOURCE_PROTOCOL && sourceProtocol < targetProtocol
            && ProtocolVersion.isRegistered(sourceProtocol) && ProtocolVersion.isRegistered(targetProtocol);
    }

    public static String versionName(int protocol) {
        return ProtocolVersion.isRegistered(protocol) ? ProtocolVersion.getProtocol(protocol).getName() : String.valueOf(protocol);
    }

    /** {@code name.zip} → {@code name (26.2).zip} next to it, with a number when that is taken. */
    public static Path defaultOutput(Path input, String versionName) {
        String file = input.getFileName().toString();
        String stem = file.toLowerCase().endsWith(".zip") ? file.substring(0, file.length() - 4) : file;
        Path candidate = input.resolveSibling(stem + " (" + versionName + ").zip");
        for (int i = 2; Files.exists(candidate); i++) {
            candidate = input.resolveSibling(stem + " (" + versionName + ") " + i + ".zip");
        }
        return candidate;
    }

    public static Result convert(Path input, Path output, Target target, Path viaDataFolder, @Nullable Progress progress) throws IOException {
        Progress report = progress == null ? (f, s) -> {} : progress;
        Stats stats = new Stats();
        try (ZipFile zip = new ZipFile(input.toFile())) {
            JsonObject meta = JsonParser.parseString(readText(zip, "metadata.json")).getAsJsonObject();
            int source = meta.has("protocol_version") ? meta.get("protocol_version").getAsInt() : 0;
            if (source == target.protocol()) {
                throw new IOException("The replay is already for protocol " + source);
            }
            if (!canConvert(source, target.protocol())) {
                throw new IOException("Cannot convert a replay from protocol " + source + " to " + target.protocol());
            }

            report.update(0f, "viaversion");
            ViaVersionSetup.ensureInitialized(viaDataFolder);
            List<ProtocolPathEntry> path = Via.getManager().getProtocolManager()
                .getProtocolPath(ProtocolVersion.getProtocol(target.protocol()), ProtocolVersion.getProtocol(source));
            if (path == null || path.isEmpty()) {
                throw new IOException("ViaVersion has no path from protocol " + source + " to " + target.protocol());
            }

            List<String> chunkNames = chunkNames(meta, zip);
            ChunkCaches caches = new ChunkCaches(zip, stats);
            long totalBytes = 0;
            for (String name : chunkNames) {
                totalBytes += Math.max(1, zip.getEntry(name).getSize());
            }

            Files.createDirectories(output.toAbsolutePath().getParent());
            Path partial = output.resolveSibling(output.getFileName() + ".part");
            try (ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(partial), 1 << 16))) {
                long done = 0;
                Session last = null;
                for (String name : chunkNames) {
                    report.update(0.95f * done / totalBytes, name);
                    byte[] data = readBytes(zip, name);
                    Session session = new Session(path, source, target.protocol(), stats);
                    byte[] converted = convertChunk(name, data, session, caches, stats);
                    putEntry(out, name, converted);
                    done += Math.max(1, zip.getEntry(name).getSize());
                    last = session;
                }

                report.update(0.96f, "level_chunk_caches");
                if (last != null) {
                    caches.convertUnused(last);
                }
                caches.write(out);

                Set<String> written = new HashSet<>(chunkNames);
                written.add("metadata.json");
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (entry.isDirectory() || written.contains(name) || CACHE_NAME.matcher(name).matches()) {
                        continue;
                    }
                    putEntry(out, name, readBytes(zip, name));
                }

                updateMetadata(meta, source, target);
                putEntry(out, "metadata.json", GSON.toJson(meta).getBytes(StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException e) {
                Files.deleteIfExists(partial);
                throw e;
            }
            Files.move(partial, output, StandardCopyOption.REPLACE_EXISTING);
            report.update(1f, "done");
            return new Result(output, source, target.protocol(), stats.packets, stats.dropped, stats.added,
                caches.count, stats.failedChunks, List.copyOf(stats.warnings));
        }
    }

    // --- one cN.flashback file -------------------------------------------------------------------------------------

    static byte[] convertChunk(String fileName, byte[] data, Session session, ChunkCaches caches, Stats stats) throws IOException {
        ByteBuf in = Unpooled.wrappedBuffer(data);
        if (in.readInt() != MAGIC) {
            throw new IOException(fileName + ": not a Flashback replay chunk");
        }
        List<String> names = new ArrayList<>();
        int count = readVarInt(in);
        for (int i = 0; i < count; i++) {
            names.add(readString(in));
        }
        int snapshotSize = in.readInt();
        int snapshotEnd = in.readerIndex() + snapshotSize;

        ActionWriter snapshot = new ActionWriter(names);
        ActionWriter actions = new ActionWriter(names);
        while (in.isReadable()) {
            ActionWriter out = in.readerIndex() < snapshotEnd ? snapshot : actions;
            int id = readVarInt(in);
            int size = in.readInt();
            ByteBuf body = in.readSlice(size);
            String name = id >= 0 && id < names.size() ? names.get(id) : "";

            if (name.equals(CONFIGURATION_PACKET)) {
                session.enterConfiguration();
                session.convertInto(body, State.CONFIGURATION, out, CONFIGURATION_PACKET);
                continue;
            }
            if (session.state == State.CONFIGURATION && !name.equals(NEXT_TICK)) {
                session.finishConfiguration(out);
            }
            switch (name) {
                case GAME_PACKET -> session.convertInto(body, State.PLAY, out, GAME_PACKET);
                case LEVEL_CHUNK_CACHED -> {
                    caches.convert(readVarInt(body.duplicate()), session);
                    out.write(id, body);
                }
                case MOVE_ENTITIES -> out.write(id, moveEntitiesWithoutZero(body));
                default -> out.write(id, body);
            }
        }

        ByteBuf result = Unpooled.buffer(data.length + 1024);
        result.writeInt(MAGIC);
        writeVarInt(result, names.size());
        for (String name : names) {
            writeString(result, name);
        }
        result.writeInt(snapshot.buf.readableBytes());
        result.writeBytes(snapshot.buf);
        result.writeBytes(actions.buf);
        byte[] bytes = new byte[result.readableBytes()];
        result.readBytes(bytes);
        return bytes;
    }

    /** A converted update_tags packet without the registries 26.2 removed; any other packet comes back as it is. */
    static ByteBuf withoutRemovedTags(ByteBuf packet, State state) {
        ByteBuf in = packet.duplicate();
        int packetId = readVarInt(in);
        if (packetId != (state == State.CONFIGURATION ? UPDATE_TAGS_CONFIGURATION : UPDATE_TAGS_PLAY)) {
            return packet;
        }
        int registries = readVarInt(in);
        int keptRegistries = 0;
        ByteBuf kept = Unpooled.buffer(packet.readableBytes());
        for (int i = 0; i < registries; i++) {
            int start = in.readerIndex();
            String registry = readString(in);
            int tags = readVarInt(in);
            for (int j = 0; j < tags; j++) {
                readString(in);
                int entries = readVarInt(in);
                for (int k = 0; k < entries; k++) {
                    readVarInt(in);
                }
            }
            if (!REMOVED_TAG_REGISTRIES.contains(registry)) {
                kept.writeBytes(in, start, in.readerIndex() - start);
                keptRegistries++;
            }
        }
        if (keptRegistries == registries) {
            return packet;
        }
        ByteBuf out = Unpooled.buffer(kept.readableBytes() + 10);
        writeVarInt(out, packetId);
        writeVarInt(out, keptRegistries);
        out.writeBytes(kept);
        return out;
    }

    /** {@code move_entities} keeps its own entity ids; id 0 must become the same negative id ViaVersion uses. */
    static ByteBuf moveEntitiesWithoutZero(ByteBuf body) {
        ByteBuf in = body.duplicate();
        boolean hasZero = false;
        int levels = readVarInt(in);
        for (int i = 0; i < levels && !hasZero; i++) {
            readString(in);
            int count = readVarInt(in);
            for (int j = 0; j < count; j++) {
                if (readVarInt(in) == 0) {
                    hasZero = true;
                    break;
                }
                in.skipBytes(37);
            }
        }
        if (!hasZero) {
            return body;
        }
        in = body.duplicate();
        ByteBuf out = Unpooled.buffer(body.readableBytes() + 16);
        levels = readVarInt(in);
        writeVarInt(out, levels);
        for (int i = 0; i < levels; i++) {
            writeString(out, readString(in));
            int count = readVarInt(in);
            writeVarInt(out, count);
            for (int j = 0; j < count; j++) {
                int entity = readVarInt(in);
                writeVarInt(out, entity == 0 ? ZERO_ENTITY_ID : entity);
                out.writeBytes(in, 37);
            }
        }
        out.writeBytes(in);
        return out;
    }

    // --- ViaVersion connection -------------------------------------------------------------------------------------

    static final class Session {
        final Connection user;
        final ProtocolPipeline pipeline;
        final Stats stats;
        final int finishConfigurationId;
        final @Nullable Protocol26_1To26_2 zeroIdProtocol;
        State state = State.CONFIGURATION;
        final List<ByteBuf> before = new ArrayList<>();
        final List<ByteBuf> after = new ArrayList<>();
        boolean collectAfter = false;

        Session(List<ProtocolPathEntry> path, int source, int target, Stats stats) {
            this.stats = stats;
            this.user = new Connection(this);
            this.pipeline = new ProtocolPipelineImpl(this.user);
            ProtocolInfo info = this.user.getProtocolInfo();
            info.setProtocolVersion(ProtocolVersion.getProtocol(target));
            info.setServerProtocolVersion(ProtocolVersion.getProtocol(source));
            info.setUsername("Flashback");
            info.setUuid(new UUID(0L, 0L));
            this.setState(State.CONFIGURATION);
            for (ProtocolPathEntry entry : path) {
                this.pipeline.add(entry.protocol());
            }
            this.zeroIdProtocol = this.pipeline.getProtocol(Protocol26_1To26_2.class);
            // finish_configuration is 2 up to 1.20.4 (cookies came in 1.20.5), 3 after
            this.finishConfigurationId = source <= 765 ? 2 : 3;
        }

        void setState(State state) {
            this.state = state;
            this.user.getProtocolInfo().setClientState(state);
            this.user.getProtocolInfo().setServerState(state);
        }

        void enterConfiguration() {
            if (this.state != State.CONFIGURATION) {
                this.setState(State.CONFIGURATION);
            }
        }

        /**
         * The recording has no finish_configuration (Flashback's player ends configuration at the first game packet),
         * but ViaVersion adds the registries a new client needs (timelines, world clocks, sound variants…) exactly
         * there. Run it through and keep only what ViaVersion added.
         */
        void finishConfiguration(ActionWriter out) {
            ByteBuf finish = Unpooled.buffer(5);
            writeVarInt(finish, this.finishConfigurationId);
            try {
                Converted converted = this.transform(finish, State.CONFIGURATION);
                for (ByteBuf extra : converted.extra()) {
                    out.write(out.id(CONFIGURATION_PACKET), extra);
                    this.stats.added++;
                }
                converted.release();
            } catch (Exception e) {
                this.stats.warn("finish_configuration: " + e);
            }
            this.setState(State.PLAY);
        }

        void convertInto(ByteBuf packet, State state, ActionWriter out, String action) {
            this.stats.packets++;
            Converted converted;
            try {
                converted = this.transform(packet.duplicate(), state);
            } catch (Exception e) {
                this.stats.dropped++;
                this.stats.warnPacket(state, packet, e);
                return;
            }
            int id = out.id(action);
            for (ByteBuf buf : converted.before()) {
                out.write(id, buf);
                this.stats.added++;
            }
            if (converted.main() != null) {
                out.write(id, withoutRemovedTags(converted.main(), state));
            } else {
                this.stats.dropped++;
            }
            for (ByteBuf buf : converted.after()) {
                out.write(id, buf);
                this.stats.added++;
            }
            converted.release();
        }

        record Converted(List<ByteBuf> before, @Nullable ByteBuf main, List<ByteBuf> after) {
            List<ByteBuf> extra() {
                List<ByteBuf> all = new ArrayList<>(this.before);
                all.addAll(this.after);
                return all;
            }

            void release() {
                this.before.forEach(ByteBuf::release);
                if (this.main != null) {
                    this.main.release();
                }
                this.after.forEach(ByteBuf::release);
            }
        }

        /** One recorded packet (varint id + body, old version) → packets for the new version. */
        Converted transform(ByteBuf packet, State state) throws Exception {
            this.before.clear();
            this.after.clear();
            this.collectAfter = false;
            int packetId = readVarInt(packet);
            PacketWrapper wrapper = PacketWrapper.create(packetId, packet, this.user);
            ByteBuf main = null;
            try {
                this.pipeline.transform(Direction.CLIENTBOUND, state, wrapper);
                if (!wrapper.isCancelled()) {
                    main = Unpooled.buffer();
                    wrapper.writeToBuffer(main);
                }
            } catch (CancelException ignored) {
                // ViaVersion dropped it: nothing like it exists in the new version
            } finally {
                this.collectAfter = true;
                this.user.channel.runPendingTasks();
                this.collectAfter = false;
            }
            if (this.zeroIdProtocol != null) {
                ProtocolStorables26_2 storables = this.user.storablesIfPresent(this.zeroIdProtocol);
                if (storables != null && storables.fakeEntityId() != ZERO_ENTITY_ID) {
                    storables.setFakeEntityId(ZERO_ENTITY_ID);
                }
            }
            return new Converted(List.copyOf(this.before), main, List.copyOf(this.after));
        }

        void captured(ByteBuf packet, boolean scheduled) {
            (scheduled || this.collectAfter ? this.after : this.before).add(packet);
        }
    }

    /** A connection without a network: what ViaVersion sends on its own is collected instead. */
    static final class Connection extends UserConnectionImpl {
        final EmbeddedChannel channel;
        final Session session;

        Connection(Session session) {
            this(new EmbeddedChannel(), session);
        }

        private Connection(EmbeddedChannel channel, Session session) {
            super(channel, false);
            // Packets ViaVersion adds are plain heap buffers, nothing pooled to hand back
            channel.config().setAllocator(new UnpooledByteBufAllocator(false, true));
            this.channel = channel;
            this.session = session;
        }

        @Override
        public void sendRawPacket(ByteBuf packet) {
            this.session.captured(packet, false);
        }

        @Override
        public void scheduleSendRawPacket(ByteBuf packet) {
            this.session.captured(packet, true);
        }

        @Override
        public ChannelFuture sendRawPacketFuture(ByteBuf packet) {
            this.session.captured(packet, false);
            return this.channel.newSucceededFuture();
        }

        @Override
        public void sendRawPacketToServer(ByteBuf packet) {
            packet.release();
        }

        @Override
        public void scheduleSendRawPacketToServer(ByteBuf packet) {
            packet.release();
        }
    }

    // --- level_chunk_caches ----------------------------------------------------------------------------------------

    static final class ChunkCaches {
        private final ZipFile zip;
        private final Stats stats;
        private final Map<Integer, List<byte[]>> files = new TreeMap<>();
        private final Map<Integer, byte[][]> converted = new TreeMap<>();
        int count = 0;

        ChunkCaches(ZipFile zip, Stats stats) throws IOException {
            this.zip = zip;
            this.stats = stats;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                Matcher matcher = CACHE_NAME.matcher(entries.nextElement().getName());
                if (matcher.matches()) {
                    int index = Integer.parseInt(matcher.group(1));
                    List<byte[]> packets = readCache(readBytes(zip, "level_chunk_caches/" + index));
                    this.files.put(index, packets);
                    this.converted.put(index, new byte[packets.size()][]);
                    this.count += packets.size();
                }
            }
        }

        static List<byte[]> readCache(byte[] data) {
            List<byte[]> packets = new ArrayList<>();
            ByteBuf in = Unpooled.wrappedBuffer(data);
            while (in.readableBytes() >= 4) {
                int size = in.readInt();
                if (size < 0 || size > in.readableBytes()) {
                    break;
                }
                byte[] packet = new byte[size];
                in.readBytes(packet);
                packets.add(packet);
            }
            return packets;
        }

        void convert(int index, Session session) {
            byte[][] done = this.converted.get(index / CHUNK_CACHE_SIZE);
            List<byte[]> originals = this.files.get(index / CHUNK_CACHE_SIZE);
            int position = index % CHUNK_CACHE_SIZE;
            if (done == null || position >= done.length || done[position] != null) {
                return;
            }
            byte[] original = originals.get(position);
            try {
                Session.Converted result = session.transform(Unpooled.wrappedBuffer(original), State.PLAY);
                try {
                    if (result.main() == null) {
                        throw new IllegalStateException("chunk packet was dropped");
                    }
                    done[position] = toBytes(result.main());
                } finally {
                    result.release();
                }
            } catch (Exception e) {
                // Left in the old format: the player then skips this chunk, the following ones keep their index
                done[position] = original;
                this.stats.failedChunks++;
                this.stats.warn("chunk " + index + ": " + e);
            }
        }

        /** Chunks the stream never used still get converted, with the state at the end of the replay. */
        void convertUnused(Session session) {
            for (Map.Entry<Integer, byte[][]> entry : this.converted.entrySet()) {
                byte[][] done = entry.getValue();
                for (int i = 0; i < done.length; i++) {
                    if (done[i] == null) {
                        this.convert(entry.getKey() * CHUNK_CACHE_SIZE + i, session);
                    }
                }
            }
        }

        void write(ZipOutputStream out) throws IOException {
            for (Map.Entry<Integer, byte[][]> entry : this.converted.entrySet()) {
                out.putNextEntry(new ZipEntry("level_chunk_caches/" + entry.getKey()));
                byte[] size = new byte[4];
                for (byte[] packet : entry.getValue()) {
                    int n = packet.length;
                    size[0] = (byte) (n >>> 24);
                    size[1] = (byte) (n >>> 16);
                    size[2] = (byte) (n >>> 8);
                    size[3] = (byte) n;
                    out.write(size);
                    out.write(packet);
                }
                out.closeEntry();
            }
        }
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    static final class ActionWriter {
        final ByteBuf buf = Unpooled.buffer(1 << 16);
        final List<String> names;

        ActionWriter(List<String> names) {
            this.names = names;
        }

        /** The action's index in this file, added to the file's table if the original never needed it. */
        int id(String action) {
            int id = this.names.indexOf(action);
            if (id < 0) {
                this.names.add(action);
                id = this.names.size() - 1;
            }
            return id;
        }

        void write(int id, ByteBuf payload) {
            writeVarInt(this.buf, id);
            this.buf.writeInt(payload.readableBytes());
            this.buf.writeBytes(payload, payload.readerIndex(), payload.readableBytes());
        }
    }

    static final class Stats {
        long packets;
        long dropped;
        long added;
        int failedChunks;
        final List<String> warnings = new ArrayList<>();
        private final Map<String, Integer> failures = new LinkedHashMap<>();

        void warn(String message) {
            if (this.warnings.size() < 50) {
                this.warnings.add(message);
            }
        }

        void warnPacket(State state, ByteBuf packet, Exception e) {
            int id = readVarInt(packet.duplicate());
            String key = state + " " + id;
            int n = this.failures.merge(key, 1, Integer::sum);
            if (n <= 3) {
                Throwable cause = e;
                while (cause.getCause() != null && cause.getCause() != cause) {
                    cause = cause.getCause();
                }
                this.warn("packet " + key + " (" + n + "): " + cause);
            }
        }
    }

    static void updateMetadata(JsonObject meta, int source, Target target) {
        JsonObject from = new JsonObject();
        from.addProperty("protocol_version", source);
        copy(meta, from, "version_string");
        copy(meta, from, "data_version");
        copy(meta, from, "uuid");
        from.addProperty("converter", "ViaVersion " + com.viaversion.viaversion.util.VersionInfo.getVersion());
        meta.add("converted_from", from);
        meta.addProperty("protocol_version", target.protocol());
        meta.addProperty("data_version", target.dataVersion());
        meta.addProperty("version_string", target.versionName());
        String uuid = meta.has("uuid") ? meta.get("uuid").getAsString() : "";
        meta.addProperty("uuid", convertedUuid(uuid, target.protocol()).toString());
    }

    /**
     * The id a copy gets. It follows from the id of the original, so the copy of a recording can be found again,
     * and converting the same recording twice gives the same id (what was edited on the copy stays with it).
     */
    public static UUID convertedUuid(String originalUuid, int targetProtocol) {
        return UUID.nameUUIDFromBytes((originalUuid + "->" + targetProtocol).getBytes(StandardCharsets.UTF_8));
    }

    private static void copy(JsonObject from, JsonObject to, String key) {
        JsonElement value = from.get(key);
        if (value != null) {
            to.add(key, value);
        }
    }

    /** Chunk files in playing order: the order of {@code chunks} in the metadata, else by number. */
    static List<String> chunkNames(JsonObject meta, ZipFile zip) {
        List<String> names = new ArrayList<>();
        if (meta.has("chunks") && meta.get("chunks").isJsonObject()) {
            for (String name : meta.getAsJsonObject("chunks").keySet()) {
                if (zip.getEntry(name) != null) {
                    names.add(name);
                }
            }
        }
        if (names.isEmpty()) {
            TreeMap<Integer, String> numbered = new TreeMap<>();
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                Matcher matcher = CHUNK_NAME.matcher(name);
                if (matcher.matches()) {
                    numbered.put(Integer.parseInt(matcher.group(1)), name);
                }
            }
            names.addAll(numbered.values());
        }
        return names;
    }

    private static void putEntry(ZipOutputStream out, String name, byte[] data) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(data);
        out.closeEntry();
    }

    private static byte[] readBytes(ZipFile zip, String name) throws IOException {
        ZipEntry entry = zip.getEntry(name);
        if (entry == null) {
            throw new IOException("Missing " + name + " in the replay");
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    private static String readText(ZipFile zip, String name) throws IOException {
        return new String(readBytes(zip, name), StandardCharsets.UTF_8);
    }

    static byte[] toBytes(ByteBuf buf) {
        byte[] bytes = new byte[buf.readableBytes()];
        buf.getBytes(buf.readerIndex(), bytes);
        return bytes;
    }

    static int readVarInt(ByteBuf buf) {
        int value = 0;
        int shift = 0;
        byte b;
        do {
            b = buf.readByte();
            value |= (b & 0x7F) << shift;
            shift += 7;
            if (shift > 35) {
                throw new IllegalStateException("VarInt too big");
            }
        } while ((b & 0x80) != 0);
        return value;
    }

    static void writeVarInt(ByteBuf buf, int value) {
        while ((value & ~0x7F) != 0) {
            buf.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        buf.writeByte(value);
    }

    static String readString(ByteBuf buf) {
        int length = readVarInt(buf);
        String value = buf.toString(buf.readerIndex(), length, StandardCharsets.UTF_8);
        buf.skipBytes(length);
        return value;
    }

    static void writeString(ByteBuf buf, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(buf, bytes.length);
        buf.writeBytes(bytes);
    }

}
