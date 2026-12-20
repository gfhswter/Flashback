package com.moulberry.flashback.overdub;

import com.moulberry.flashback.Flashback;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The frames of a take in a file, so its length doesn't depend on memory. They are written a few seconds at a time
 * while the take is recorded, and read the same way while it plays: every page can be read on its own.
 * <p>The file: {@link #MAGIC}, the size of the header and the header (compressed NBT, the take without its frames), then
 * for each page its number of frames, its size and its frames (compressed NBT), and after the last page a zero and the
 * total number of frames. A file without that ending is a take that was never finished; {@link #recover} ends it.
 */
final class OverdubFrames extends AbstractList<OverdubTake.Frame> implements RandomAccess {
    static final byte[] MAGIC = "FBDUBEL3".getBytes(StandardCharsets.US_ASCII);
    static final int PAGE_TICKS = 100;
    // A page ends early when this many blocks changed in it, so one page never gets too large to read
    private static final int PAGE_BLOCKS = 100_000;
    private static final int CACHED_PAGES = 4;
    private static final int MAX_HEADER_BYTES = 8 * 1024 * 1024;
    private static final long MAX_PAGE_NBT = 2048L * 1024 * 1024;
    private static final int READER_THREADS = Math.clamp(Runtime.getRuntime().availableProcessors() / 2, 1, 6);
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("Flashback take writer").factory());
    private static final ExecutorService READERS = Executors.newFixedThreadPool(READER_THREADS, Thread.ofPlatform().daemon().name("Flashback take reader ", 0).factory());
    // Files being recorded or saved by this game, which are not leftovers
    private static final Set<Path> ACTIVE = ConcurrentHashMap.newKeySet();

    private static final class Page {
        final int first;
        final int count;
        long offset = -1;
        int length;
        // Until it is in the file
        @Nullable List<OverdubTake.Frame> unwritten;

        Page(int first, int count) {
            this.first = first;
            this.count = count;
        }
    }

    record Opened(CompoundTag header, OverdubFrames frames) {}

    private volatile Path file;
    private final boolean hasActor;
    private final List<Page> pages = new ArrayList<>();
    private List<OverdubTake.Frame> open = new ArrayList<>();
    private int openFirst;
    private int openBlocks;
    private int size;
    // Only frames with changed blocks; complete while recording, else once scanned
    private final TreeMap<Integer, List<OverdubTake.BlockChange>> blocks = new TreeMap<>();
    private long end;
    private volatile int writtenFrames;
    private @Nullable IOException writeError;
    private boolean finished;
    private final LinkedHashMap<Page, CompletableFuture<List<OverdubTake.Frame>>> cache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Page, CompletableFuture<List<OverdubTake.Frame>>> eldest) {
            return this.size() > CACHED_PAGES;
        }
    };
    private final Map<Page, CompletableFuture<List<OverdubTake.Frame>>> scanning = new HashMap<>();

    private OverdubFrames(Path file, boolean hasActor) {
        this.file = file;
        this.hasActor = hasActor;
    }

    /** A new take; frames are added with {@link #append} until {@link #finish}. */
    static OverdubFrames create(Path file, CompoundTag header) throws IOException {
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        NbtIo.writeCompressed(header, encoded);
        OverdubFrames frames = new OverdubFrames(file, header.contains("actor"));
        ByteBuffer buffer = ByteBuffer.allocate(MAGIC.length + 4 + encoded.size());
        buffer.put(MAGIC).putInt(encoded.size()).put(encoded.toByteArray()).flip();
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            writeFully(channel, buffer, 0);
        }
        frames.end = MAGIC.length + 4L + encoded.size();
        ACTIVE.add(file.toAbsolutePath());
        return frames;
    }

    static boolean isPaged(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            return java.util.Arrays.equals(input.readNBytes(MAGIC.length), MAGIC);
        }
    }

    static boolean isActive(Path file) {
        return ACTIVE.contains(file.toAbsolutePath());
    }

    static Opened open(Path file) throws IOException {
        return open(file, false);
    }

    private static Opened open(Path file, boolean unfinished) throws IOException {
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            long length = channel.size();
            int headerSize = readInt(channel, MAGIC.length);
            if (headerSize <= 0 || headerSize > MAX_HEADER_BYTES || MAGIC.length + 4L + headerSize > length) throw new IOException("Invalid overdub header");
            CompoundTag header = NbtIo.readCompressed(new ByteArrayInputStream(read(channel, MAGIC.length + 4L, headerSize)), NbtAccounter.create(4L * MAX_HEADER_BYTES));
            OverdubFrames frames = new OverdubFrames(file, header.contains("actor"));
            long at = MAGIC.length + 4L + headerSize;
            while (true) {
                if (at + 8 > length) {
                    if (unfinished) break;
                    throw new IOException("The overdub file is incomplete");
                }
                int count = readInt(channel, at);
                int size = readInt(channel, at + 4);
                if (count == 0) {
                    if (size == frames.size || unfinished) break;
                    throw new IOException("The overdub file is incomplete");
                }
                if (count < 0 || size <= 0 || at + 8 + size > length || (long) frames.size + count > OverdubTake.MAX_DURATION_TICKS) {
                    if (unfinished) break;
                    throw new IOException("Invalid overdub page");
                }
                Page page = new Page(frames.size, count);
                page.offset = at;
                page.length = size;
                if (unfinished) {
                    // The computer may have gone off while this page was written
                    try {
                        frames.read(page);
                    } catch (IOException | RuntimeException broken) {
                        break;
                    }
                }
                frames.pages.add(page);
                frames.size += count;
                at += 8L + size;
            }
            frames.end = at;
            frames.openFirst = frames.size;
            frames.writtenFrames = frames.size;
            frames.finished = !unfinished;
            return new Opened(header, frames);
        }
    }

    /** Ends a take that was being recorded when the game stopped. Returns whether there was anything in it. */
    static boolean recover(Path part, Path destination) throws IOException {
        OverdubFrames frames = open(part, true).frames();
        if (frames.size == 0) return false;
        frames.finish(destination);
        return true;
    }

    /** Copies a take, with another header. */
    static void copy(Path from, Path to, Consumer<CompoundTag> change) throws IOException {
        Opened opened = open(from);
        change.accept(opened.header());
        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        NbtIo.writeCompressed(opened.header(), encoded);
        try (FileChannel in = FileChannel.open(from, StandardOpenOption.READ);
             FileChannel out = FileChannel.open(to, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            ByteBuffer buffer = ByteBuffer.allocate(MAGIC.length + 4 + encoded.size());
            buffer.put(MAGIC).putInt(encoded.size()).put(encoded.toByteArray()).flip();
            while (buffer.hasRemaining()) out.write(buffer);
            long at = MAGIC.length + 4L + readInt(in, MAGIC.length), size = in.size();
            while (at < size) {
                long moved = in.transferTo(at, size - at, out);
                if (moved <= 0) throw new IOException("Unable to copy the overdub");
                at += moved;
            }
        }
    }

    Path file() {
        return this.file;
    }

    @Override
    public synchronized int size() {
        return this.size;
    }

    @Override
    public OverdubTake.Frame get(int index) {
        Page page;
        CompletableFuture<List<OverdubTake.Frame>> loading;
        synchronized (this) {
            Objects.checkIndex(index, this.size);
            if (index >= this.openFirst) return this.open.get(index - this.openFirst);
            int at = pageOf(index);
            page = this.pages.get(at);
            loading = load(page);
            // Playing on goes into the next page soon: it is read before it is needed
            if (index - page.first >= page.count / 2 && at + 1 < this.pages.size()) load(this.pages.get(at + 1));
        }
        return join(page, loading).get(index - page.first);
    }

    /** The changed blocks of every frame that changed any. Complete while recording and after {@link #scan}. */
    NavigableMap<Integer, List<OverdubTake.BlockChange>> blocks() {
        return this.blocks;
    }

    /** Frames that are safely in the file. */
    int writtenFrames() {
        return this.writtenFrames;
    }

    /** Reads all frames in order, several pages at a time. */
    static void scan(List<OverdubTake.Frame> frames, Consumer<OverdubTake.Frame> consumer) {
        if (frames instanceof OverdubFrames paged) paged.scan(consumer);
        else frames.forEach(consumer);
    }

    private void scan(Consumer<OverdubTake.Frame> consumer) {
        List<Page> all;
        List<OverdubTake.Frame> rest;
        synchronized (this) {
            all = List.copyOf(this.pages);
            rest = List.copyOf(this.open);
        }
        ArrayDeque<Page> window = new ArrayDeque<>();
        int next = 0;
        try {
            while (next < all.size() || !window.isEmpty()) {
                synchronized (this) {
                    while (next < all.size() && window.size() < READER_THREADS + 2) {
                        Page page = all.get(next++);
                        this.scanning.put(page, load(page));
                        window.add(page);
                    }
                }
                Page page = window.peek();
                CompletableFuture<List<OverdubTake.Frame>> loading;
                synchronized (this) {
                    loading = this.scanning.get(page);
                    this.cache.put(page, loading);
                }
                for (OverdubTake.Frame frame : join(page, loading)) consumer.accept(frame);
                window.remove();
                synchronized (this) {
                    this.scanning.remove(page);
                }
            }
            rest.forEach(consumer);
        } finally {
            synchronized (this) {
                this.scanning.clear();
            }
        }
    }

    // Recording

    synchronized void append(OverdubTake.Frame frame) {
        if (this.finished || frame.tick() != this.size) throw new IllegalStateException("Overdub frames must be consecutive");
        this.open.add(frame);
        this.size++;
        if (!frame.blocks().isEmpty()) {
            this.blocks.put(frame.tick(), frame.blocks());
            this.openBlocks += frame.blocks().size();
        }
        if (this.open.size() >= PAGE_TICKS || this.openBlocks >= PAGE_BLOCKS) {
            closePage();
            WRITER.execute(this::writePages);
        }
    }

    private void closePage() {
        if (this.open.isEmpty()) return;
        Page page = new Page(this.openFirst, this.open.size());
        page.unwritten = List.copyOf(this.open);
        this.pages.add(page);
        this.open = new ArrayList<>();
        this.openFirst = this.size;
        this.openBlocks = 0;
    }

    /** Writer thread: what can't be written stays in memory and is tried again with the next page. */
    private void writePages() {
        while (true) {
            Page page;
            long at;
            synchronized (this) {
                page = this.pages.stream().filter(candidate -> candidate.offset < 0).findFirst().orElse(null);
                if (page == null) return;
                at = this.end;
            }
            try {
                ByteArrayOutputStream encoded = new ByteArrayOutputStream(1 << 16);
                CompoundTag root = new CompoundTag();
                root.put("frames", OverdubStore.encodeFrames(page.unwritten));
                NbtIo.writeCompressed(root, encoded);
                byte[] bytes = encoded.toByteArray();
                // A page in the file must be readable
                decode(bytes, page);
                ByteBuffer buffer = ByteBuffer.allocate(8 + bytes.length);
                buffer.putInt(page.count).putInt(bytes.length).put(bytes).flip();
                try (FileChannel channel = FileChannel.open(this.file, StandardOpenOption.WRITE)) {
                    // After going back in the take the old pages are still there
                    channel.truncate(at);
                    writeFully(channel, buffer, at);
                }
                synchronized (this) {
                    page.offset = at;
                    page.length = bytes.length;
                    this.cache.put(page, CompletableFuture.completedFuture(page.unwritten));
                    page.unwritten = null;
                    this.end = at + 8L + bytes.length;
                    this.writtenFrames = page.first + page.count;
                    this.writeError = null;
                }
            } catch (IOException | RuntimeException exception) {
                synchronized (this) {
                    if (this.writeError == null) Flashback.LOGGER.error("Unable to write the overdub take to {}", this.file, exception);
                    this.writeError = exception instanceof IOException io ? io : new IOException("Unable to write the overdub take", exception);
                }
                return;
            }
        }
    }

    /** Server thread of the recording: drops everything from frame {@code frames} on. */
    void truncate(int frames) {
        try {
            WRITER.submit(() -> {}).get();
        } catch (InterruptedException | ExecutionException exception) {
            throw new IllegalStateException("Unable to go back in the take", exception);
        }
        synchronized (this) {
            if (this.finished) throw new IllegalStateException("The take is already finished");
            if (frames >= this.size) return;
            List<OverdubTake.Frame> kept;
            if (frames >= this.openFirst) {
                kept = this.open.subList(0, frames - this.openFirst);
            } else {
                int at = pageOf(frames);
                Page page = this.pages.get(at);
                kept = frames == page.first ? List.of() : join(page, load(page)).subList(0, frames - page.first);
                if (page.offset >= 0) this.end = page.offset;
                List<Page> dropped = this.pages.subList(at, this.pages.size());
                dropped.forEach(this.cache::remove);
                dropped.clear();
                this.openFirst = page.first;
                this.writtenFrames = Math.min(this.writtenFrames, page.first);
            }
            this.open = new ArrayList<>(kept);
            this.blocks.tailMap(frames, true).clear();
            this.openBlocks = this.open.stream().mapToInt(frame -> frame.blocks().size()).sum();
            this.size = frames;
        }
    }

    /** Writes what is left and moves the file to its place. After a failure nothing is lost and it can be called again. */
    void finish(Path destination) throws IOException {
        try {
            WRITER.submit(() -> {
                synchronized (this) {
                    if (this.finished) return null;
                    closePage();
                    this.writeError = null;
                }
                writePages();
                synchronized (this) {
                    if (this.writeError != null) throw this.writeError;
                    if (this.size == 0) throw new IOException("The overdub is empty");
                    Path part = this.file;
                    try (FileChannel channel = FileChannel.open(part, StandardOpenOption.WRITE)) {
                        channel.truncate(this.end);
                        ByteBuffer ending = ByteBuffer.allocate(8);
                        ending.putInt(0).putInt(this.size).flip();
                        writeFully(channel, ending, this.end);
                        channel.force(true);
                    }
                    try {
                        Files.move(part, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    } catch (AtomicMoveNotSupportedException exception) {
                        Files.move(part, destination, StandardCopyOption.REPLACE_EXISTING);
                    }
                    this.file = destination;
                    this.finished = true;
                    ACTIVE.remove(part.toAbsolutePath());
                }
                return null;
            }).get();
        } catch (InterruptedException exception) {
            throw new IOException("Saving the overdub was interrupted", exception);
        } catch (ExecutionException exception) {
            throw exception.getCause() instanceof IOException io ? io : new IOException("Unable to save the overdub", exception.getCause());
        }
    }

    /** Throws an unfinished take away. */
    void discard() {
        WRITER.execute(() -> {
            synchronized (this) {
                if (this.finished) return;
                this.finished = true;
                Path part = this.file;
                try {
                    Files.deleteIfExists(part);
                } catch (IOException exception) {
                    Flashback.LOGGER.warn("Unable to remove the cancelled take {}", part, exception);
                }
                ACTIVE.remove(part.toAbsolutePath());
            }
        });
    }

    // Reading

    /** Holding the lock. */
    private int pageOf(int index) {
        int low = 0, high = this.pages.size() - 1;
        while (low < high) {
            int middle = (low + high + 1) >>> 1;
            if (this.pages.get(middle).first <= index) low = middle;
            else high = middle - 1;
        }
        return low;
    }

    /** Holding the lock. */
    private CompletableFuture<List<OverdubTake.Frame>> load(Page page) {
        if (page.unwritten != null) return CompletableFuture.completedFuture(page.unwritten);
        CompletableFuture<List<OverdubTake.Frame>> loading = this.cache.get(page);
        if (loading == null) loading = this.scanning.get(page);
        if (loading == null) {
            loading = CompletableFuture.supplyAsync(() -> {
                try {
                    return read(page);
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }, READERS);
            this.cache.put(page, loading);
        }
        return loading;
    }

    private List<OverdubTake.Frame> join(Page page, CompletableFuture<List<OverdubTake.Frame>> loading) {
        try {
            return loading.join();
        } catch (CompletionException exception) {
            synchronized (this) {
                this.cache.remove(page, loading);
            }
            if (exception.getCause() instanceof RuntimeException cause) throw cause;
            throw exception;
        }
    }

    private List<OverdubTake.Frame> read(Page page) throws IOException {
        byte[] bytes;
        try (FileChannel channel = FileChannel.open(this.file, StandardOpenOption.READ)) {
            bytes = read(channel, page.offset + 8, page.length);
        }
        return decode(bytes, page);
    }

    private List<OverdubTake.Frame> decode(byte[] bytes, Page page) throws IOException {
        CompoundTag root = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.create(MAX_PAGE_NBT));
        List<OverdubTake.Frame> frames = OverdubStore.decodeFrames(root.getListOrEmpty("frames"), this.hasActor);
        if (frames.size() != page.count) throw new IOException("Invalid overdub page");
        for (int i = 0; i < frames.size(); i++) {
            if (frames.get(i).tick() != page.first + i) throw new IOException("Overdub frames must be consecutive");
        }
        return frames;
    }

    private static byte[] read(FileChannel channel, long at, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        while (buffer.hasRemaining()) {
            int count = channel.read(buffer, at + buffer.position());
            if (count < 0) throw new IOException("The overdub file is incomplete");
        }
        return buffer.array();
    }

    private static int readInt(FileChannel channel, long at) throws IOException {
        return ByteBuffer.wrap(read(channel, at, 4)).getInt();
    }

    private static void writeFully(FileChannel channel, ByteBuffer buffer, long at) throws IOException {
        while (buffer.hasRemaining()) at += channel.write(buffer, at);
    }

    // The frames are compared by what they are, not by reading all of them

    @Override
    public boolean equals(Object other) {
        return this == other;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }
}
