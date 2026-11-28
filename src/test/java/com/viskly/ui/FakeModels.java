// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import com.viskly.asr.ModelLoadException;
import com.viskly.asr.SpeechEngine;
import com.viskly.asr.TranscriptionEngine;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelFile;
import com.viskly.model.ModelSpec;
import com.viskly.model.ModelStore;
import com.viskly.settings.Settings;
import com.viskly.settings.TestSettings;

/**
 * A real {@link ModelStore} and a real {@link SpeechEngine} with nothing real behind them:
 * the downloads come from a server on this machine that can be told to crawl, stall, cut
 * the connection or refuse, and "loading" a model is a pause and an object.
 *
 * <p>For the tests of the Models section and for {@link SettingsPreview}, which shows
 * every state of it without the network and without a gigabyte of anything. A model is
 * "installed" by a file of the right length with no content: the store judges by length,
 * having checked the hash when the file arrived, and a file extended to its length takes
 * no room on disk. What the server sends is zeros, so the checksum of a download that is
 * allowed to finish can be known beforehand.
 */
final class FakeModels implements AutoCloseable {

    /**
     * Above this a file's checksum is not worked out unless asked for, and its download can
     * never verify: hashing the gigabytes of a whole catalogue takes several seconds, which
     * a test that only wants a download to be interrupted should not pay.
     */
    static final long HASHED_UP_TO = 120_000_000L;

    /** How the server treats the files of one model. Change it at any time. */
    static final class Line {
        /** This many bytes of every response go out at once; the rest at {@link #trickle}. */
        volatile long fast = Long.MAX_VALUE;
        /** Bytes per second after the fast part. 0 holds the connection open and sends nothing. */
        volatile int trickle;
        /** Drops the connection after this many bytes of a response. Negative: never. */
        volatile long cutAfter = -1;
        /** Answers with this status and no body. 0: answers properly. */
        volatile int status;
        /** Sends something other than what the checksum expects. */
        volatile boolean damaged;
        /**
         * Answers a request for the rest of a file with the whole file and a 200, as a
         * proxy that does not pass the Range header on does.
         */
        volatile boolean ignoresRange;
        /** Added to {@link #cutAfter} after every response it cut: each gets a little further. */
        volatile long cutGrowth;
    }

    final Path directory;
    final Settings settings;
    final ModelStore store;
    final SpeechEngine engine;
    /** Every request, as "path" or "path bytes=N-". */
    final List<String> requests = new CopyOnWriteArrayList<>();
    /** Names of the models that will not load, and what the runtime says about each. */
    final Map<String, String> broken = new ConcurrentHashMap<>();
    /** How long a load takes. */
    volatile long loadMillis;
    /** While set, a load waits here until it is released: a load of a known length. */
    volatile CountDownLatch loadGate;

    private final HttpServer server;
    private final Map<String, Line> lines = new ConcurrentHashMap<>();
    private final Map<String, Long> sizes = new ConcurrentHashMap<>();
    private final Set<Thread> held = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    /**
     * @param home   a folder of the caller's own; the models go into {@code home/models}
     *               and the settings beside them
     * @param shapes the catalogue to imitate: names, sizes and file names are kept, the
     *               addresses and checksums are replaced
     */
    FakeModels(Path home, List<ModelSpec> shapes) throws IOException {
        this(home.resolve("models"), TestSettings.in(home, home.resolve("models/none.bin")), shapes);
    }

    /** Over settings the caller already has, for the preview. */
    FakeModels(Path directory, Settings settings, List<ModelSpec> shapes) throws IOException {
        this(directory, settings, shapes, HASHED_UP_TO);
    }

    /** @param hashedUpTo files up to this size can be downloaded to the end and verify */
    FakeModels(Path directory, Settings settings, List<ModelSpec> shapes, long hashedUpTo)
            throws IOException {
        this.directory = directory;
        this.settings = settings;

        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        // A stalled response holds its thread for as long as the stall lasts.
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.createContext("/", this::answer);
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/";

        List<ModelSpec> catalogue = new ArrayList<>();
        for (ModelSpec shape : shapes) {
            List<ModelFile> files = new ArrayList<>();
            for (ModelFile file : shape.files()) {
                sizes.put("/" + shape.id() + "/" + file.name(), file.bytes());
                files.add(new ModelFile(file.name(), base + shape.id() + "/" + file.name(),
                        file.bytes() <= hashedUpTo ? zerosHash(file.bytes()) : "0".repeat(64),
                        file.bytes()));
            }
            catalogue.add(new ModelSpec(shape.id(), shape.name(), shape.family(), shape.languages(),
                    shape.ramMegabytes(), shape.goodFor(), shape.licence(), files));
        }
        store = new ModelStore(directory, settings, catalogue);
        engine = new SpeechEngine(store, this::load);
    }

    /** A catalogue entry for tests: one ggml file of this size. */
    static ModelSpec whisper(String id, String name, long bytes, int ramMegabytes) {
        return new ModelSpec(id, name, ModelSpec.Family.WHISPER, "99 languages", ramMegabytes,
                "For tests.", "MIT",
                List.of(new ModelFile("ggml-" + id + ".bin", "unused", "unused", bytes)));
    }

    Line line(String modelId) {
        return lines.computeIfAbsent(modelId, id -> new Line());
    }

    /** Puts a catalogue model on disk as the store expects to find it, without content. */
    InstalledModel seed(String modelId) throws IOException {
        ModelSpec spec = store.spec(modelId).orElseThrow();
        for (ModelFile file : spec.files()) {
            Path target = spec.files().size() == 1
                    ? store.location(spec) : store.location(spec).resolve(file.name());
            hollow(target, file.bytes(), new byte[0]);
        }
        return store.installed(modelId).orElseThrow();
    }

    /** A ggml file of the user's own, in the models folder or wherever {@code file} points. */
    static Path ggml(Path file, long bytes) throws IOException {
        // The four bytes ModelStore.install looks for; the rest is nothing.
        hollow(file, bytes, "lmgg".getBytes(StandardCharsets.US_ASCII));
        return file;
    }

    private static void hollow(Path file, long bytes, byte[] start) throws IOException {
        Files.createDirectories(file.getParent());
        try (RandomAccessFile out = new RandomAccessFile(file.toFile(), "rw")) {
            out.write(start);
            out.setLength(bytes);
        }
    }

    private TranscriptionEngine load(InstalledModel model) throws ModelLoadException {
        try {
            Thread.sleep(loadMillis);
            CountDownLatch gate = loadGate;
            if (gate != null) {
                gate.await();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String complaint = broken.get(model.name());
        if (complaint != null) {
            throw new ModelLoadException(complaint);
        }
        return new TranscriptionEngine() {
            @Override
            public String transcribe(float[] samples, Request request) {
                return "";
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void close() {
            }
        };
    }

    private void answer(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String range = exchange.getRequestHeaders().getFirst("Range");
        requests.add(path + (range == null ? "" : " " + range));
        Long size = sizes.get(path);
        Line line = line(path.split("/")[1]);
        if (size == null || line.status != 0) {
            exchange.sendResponseHeaders(size == null ? 404 : line.status, -1);
            exchange.close();
            return;
        }
        long from = range == null || line.ignoresRange
                ? 0 : Long.parseLong(range.replace("bytes=", "").replace("-", ""));
        if (from >= size) {
            exchange.sendResponseHeaders(416, -1);
            exchange.close();
            return;
        }
        exchange.sendResponseHeaders(from > 0 ? 206 : 200, size - from);
        byte[] chunk = new byte[16 * 1024];
        if (line.damaged) {
            java.util.Arrays.fill(chunk, (byte) 7);
        }
        long sent = 0;
        long left = size - from;
        held.add(Thread.currentThread());
        try (OutputStream out = exchange.getResponseBody()) {
            while (left > 0 && !closed) {
                long cut = line.cutAfter;
                if (cut >= 0 && sent >= cut) {
                    out.flush();
                    // Fewer bytes than promised: closing now is what a reset looks like
                    // from the other end.
                    exchange.close();
                    line.cutAfter = cut + line.cutGrowth;
                    return;
                }
                if (sent >= line.fast) {
                    int rate = line.trickle;
                    if (rate <= 0) {
                        Thread.sleep(200); // a connection that is open and silent
                        continue;
                    }
                    Thread.sleep(Math.max(1, chunk.length * 1000L / rate));
                }
                int n = (int) Math.min(chunk.length, left);
                if (cut >= 0) {
                    n = (int) Math.min(n, cut - sent);
                }
                out.write(chunk, 0, n);
                out.flush();
                sent += n;
                left -= n;
            }
        } catch (IOException e) {
            // the other end hung up: a cancelled download, or the short response above
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            held.remove(Thread.currentThread());
        }
    }

    private static String zerosHash(long bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] zeros = new byte[1 << 16];
            for (long left = bytes; left > 0; left -= zeros.length) {
                digest.update(zeros, 0, (int) Math.min(zeros.length, left));
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        closed = true;
        // A load left waiting would hold the engine's lock, and destroy() below with it.
        CountDownLatch gate = loadGate;
        if (gate != null) {
            gate.countDown();
        }
        held.forEach(Thread::interrupt);
        server.stop(0);
        engine.destroy();
    }
}
