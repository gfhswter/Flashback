package com.moulberry.flashback;

import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minecraft loads its classes one after another, each at the moment it is needed first: that is most of the wait for
 * the menu, and again for the first replay. The same classes are needed every time, so a few threads read them ahead,
 * in the order the game asks for them. They are only loaded here, not initialized, so nothing runs earlier than it would.
 *
 * <p>One thing decides which classes may be read ahead. Mixin changes classes under a single lock, and whoever loads a
 * class waits for that lock while keeping the class to itself. If Mixin, under its lock, needs that very class for its own
 * work, both wait forever. So what Mixin works with comes first in the list, up to an empty line, and is loaded before
 * there is any other thread. Only classes Mixin never loads itself are left to the threads: it reads those of the game as
 * bytes. The last one of the first part has a mixin that uses MixinExtras, which sets itself up at the first of those.
 *
 * <p>The game waits until the threads are done, so that nothing else is in the middle of anything meanwhile. When it went
 * on beside them the start was half a second shorter still, but about one in 170 stopped for good, right after MixinExtras
 * had begun to set itself up in one of the threads.
 *
 * <p>The list is what a start and two opened replays loaded; the first part is what was loaded with Mixin's lock held. A
 * name that isn't there any more is skipped, and the game works the same without any of it.
 */
public final class Preload implements PreLaunchEntrypoint {

    private static final String LIST = "/flashback-preload.txt";
    private static final int MOST_THREADS = 6;

    @Override
    public void onPreLaunch() {
        int threads = Math.min(MOST_THREADS, Runtime.getRuntime().availableProcessors() / 2);
        if (threads < 2 || Boolean.getBoolean("flashback.noPreload")) {
            return;
        }
        List<String> names;
        try (InputStream stream = Preload.class.getResourceAsStream(LIST)) {
            if (stream == null) {
                return;
            }
            names = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).lines().toList();
        } catch (Exception exception) {
            return;
        }
        ClassLoader loader = Preload.class.getClassLoader();
        int usedByMixin = names.indexOf("");
        if (usedByMixin < 0) {
            return;
        }
        names.subList(0, usedByMixin).forEach(name -> load(name, loader));

        List<String> ahead = names.subList(usedByMixin + 1, names.size());
        AtomicInteger next = new AtomicInteger();
        Thread[] started = new Thread[threads];
        for (int i = 0; i < threads; i++) {
            Thread thread = new Thread(() -> {
                for (int index; (index = next.getAndIncrement()) < ahead.size(); ) {
                    load(ahead.get(index), loader);
                }
            }, "Flashback preload " + i);
            thread.setDaemon(true);
            thread.start();
            started[i] = thread;
        }
        try {
            for (Thread thread : started) {
                thread.join();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static void load(String name, ClassLoader loader) {
        try {
            Class.forName(name, false, loader);
        } catch (Throwable ignored) {
            // Whoever really needs it gets the same error, and tells about it
        }
    }

}
