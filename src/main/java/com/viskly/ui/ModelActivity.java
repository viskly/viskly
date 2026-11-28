// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.viskly.asr.SpeechEngine;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelDownload;
import com.viskly.model.ModelStore;

/**
 * What is being done to the models right now: the download in progress, the model being
 * loaded, the file being copied in, and how the last attempt at each ended.
 *
 * <p>It exists so that none of this lives in a widget. A download of a gigabyte outlasts
 * the window that started it: the window is closed, another section is opened, and when
 * the Models section is looked at again the card has to show where the transfer is, not
 * where the card was when it was last painted. The window owns one of these from the
 * moment the application starts and the pane only reads it.
 *
 * <p><b>One download at a time.</b> The store has a single transfer and a single
 * {@code cancel()}, so a second download cannot run beside the first. The other Download
 * buttons are switched off while one runs rather than queued behind it: a queue is state
 * with questions of its own (what becomes of it when the first transfer fails, how an
 * entry is taken out again) for a list from which hardly anyone wants three.
 *
 * <p><b>Trying again by itself.</b> The store resumes a partial file when asked again,
 * but it does not ask again: a connection that drops ends the download with a failure.
 * On a poor connection that would mean pressing Resume every few minutes for an hour, so
 * the asking again is done here, and only where it can help: something of the model is on
 * disk to continue from, and the attempt did not end by throwing away what it had (a
 * damaged file, removed by the store, is not fetched again unasked). An attempt that
 * brought new bytes starts the count afresh, so a line that drops every few megabytes
 * still gets there; attempts that bring nothing are spaced further and further apart and
 * given up after the last delay. Cancel ends the waiting too.
 *
 * <p>That alone has no end where the server does not resume. A proxy that answers a
 * request for the rest of a file with the whole file makes every attempt start at zero,
 * and on a line that drops, any attempt that happens to get further than the one before
 * counts as progress. So the bytes fetched are added up over all attempts, and a download
 * that has fetched {@value #MOST_TIMES_OVER} times the size of its model without finishing
 * is given up as interrupted. A line that only drops never comes near that: with resuming,
 * each byte is fetched once.
 *
 * <p><b>Threads.</b> Everything here may be called from the event thread and returns at
 * once; the work runs on threads of its own. The listener is called from those threads,
 * up to a few times a second, and has to take itself to the event thread.
 */
final class ModelActivity {

    private static final Logger log = LoggerFactory.getLogger(ModelActivity.class);

    /**
     * How long to wait before asking again, by the number of attempts in a row that
     * brought nothing. After the last one the download is reported as interrupted.
     */
    private static final long[] RETRY_DELAYS_MILLIS = {3_000, 10_000, 30_000, 60_000};
    /**
     * How many times the size of a model its download may fetch before it is given up.
     * Three, so that one fresh start after a damaged file and a retry or two on top of it
     * still fit, and a download that goes round in circles does not go on all night with
     * the window closed.
     */
    static final int MOST_TIMES_OVER = 3;
    /** How often the bytes on disk are looked at while a transfer runs. */
    private static final long TICK_MILLIS = 1_000;
    /** The store reports once per megabyte; more often than this the window gains nothing. */
    private static final long NOTIFY_NANOS = 200_000_000L;

    enum Phase {
        /** Asked for, no byte yet. */
        CONNECTING,
        RUNNING,
        /** The checksum is being worked out. Cancel has nothing to stop here. */
        CHECKING,
        /** The connection failed and the next attempt has a time. */
        WAITING,
        /** Cancel was pressed; the store notices at its next read. */
        STOPPING
    }

    /**
     * The download in progress, as it is at the moment of asking.
     *
     * @param quietSeconds   how long no byte has arrived, while {@code RUNNING}
     * @param retryInSeconds until the next attempt, while {@code WAITING}
     * @param reason         why the last attempt ended, while {@code WAITING}; else empty
     */
    record Transfer(String id, Phase phase, long received, long total, long bytesPerSecond,
                    long quietSeconds, long retryInSeconds, String reason) {
    }

    /**
     * How the last download of a model ended, when it did not end well.
     *
     * @param message     the store's own sentence, or the one about going round in circles
     * @param resumable   part of the model is on disk and the next attempt continues from it
     * @param startedOver given up after fetching the model several times over: this server
     *                    does not continue a download, so "continues" is not to be promised
     */
    record Problem(String message, boolean resumable, boolean startedOver) {

        Problem(String message, boolean resumable) {
            this(message, resumable, false);
        }
    }

    /** What the card says when a download is given up for fetching the same bytes again. */
    static final String IN_CIRCLES = "The download kept starting from the beginning: the "
            + "connection drops, and the server, or a proxy on the way to it, does not "
            + "continue where it stopped. Stopped after fetching " + MOST_TIMES_OVER
            + " times the size of the model.";

    private final ModelStore store;
    private final SpeechEngine engine;
    private final long[] retryDelays;
    private final long tickMillis;
    private final LongSupplier nanos;

    private final Map<String, Problem> problems = new ConcurrentHashMap<>();
    private volatile Runnable listener = () -> { };

    private final Object lock = new Object();
    // All guarded by the lock.
    private String id;
    private Phase phase;
    private long received;
    private long total;
    /** The most this attempt has reported; less on disk afterwards means bytes were discarded. */
    private long peak;
    /** Where this attempt began: what was kept, or zero when the server would not resume. */
    private long attemptFrom;
    private boolean firstReport;
    private long lastGain;
    private long retryAt;
    private String reason = "";
    private boolean cancelRequested;
    private long lastNotify;
    /** Counts the downloads started, so the watcher of an earlier one knows it is over. */
    private long started;
    private final TransferRate rate = new TransferRate();

    private volatile Path loading;
    private volatile boolean installing;
    private volatile String notice = "";

    ModelActivity(ModelStore store, SpeechEngine engine) {
        this(store, engine, RETRY_DELAYS_MILLIS, TICK_MILLIS, System::nanoTime);
    }

    /** For tests and the preview, which cannot wait a minute for a retry. */
    ModelActivity(ModelStore store, SpeechEngine engine, long[] retryDelaysMillis,
                  long tickMillis, LongSupplier nanos) {
        this.store = store;
        this.engine = engine;
        this.retryDelays = retryDelaysMillis.clone();
        this.tickMillis = tickMillis;
        this.nanos = nanos;
    }

    /** One listener: the window. Called off the event thread. */
    void onChange(Runnable listener) {
        this.listener = listener;
    }

    // ------------------------------------------------------------------ what is going on

    Optional<Transfer> transfer() {
        synchronized (lock) {
            if (id == null) {
                return Optional.empty();
            }
            long now = nanos.getAsLong();
            long quiet = phase == Phase.RUNNING ? Math.max(0, (now - lastGain) / 1_000_000_000L) : 0;
            // Rounded up, so the countdown ends on "1 s" and not on a second of "0 s".
            long retry = phase == Phase.WAITING
                    ? Math.max(0, (retryAt - now + 999_999_999L) / 1_000_000_000L) : 0;
            return Optional.of(new Transfer(id, phase, received, total, rate.bytesPerSecond(),
                    quiet, retry, reason));
        }
    }

    Optional<Problem> problem(String modelId) {
        return Optional.ofNullable(problems.get(modelId));
    }

    /** Where the model being loaded into memory is, while one is. */
    Optional<Path> loading() {
        return Optional.ofNullable(loading);
    }

    /** True while a file from disk is copied in and tried. */
    boolean installing() {
        return installing;
    }

    /** What became of the last file chosen from disk, when it was refused. Else empty. */
    String notice() {
        return notice;
    }

    // ------------------------------------------------------------------ downloading

    /** Starts or resumes the download of a catalogue model. Ignored while another runs. */
    void download(String modelId) {
        long size = store.spec(modelId).map(spec -> spec.downloadBytes()).orElse(0L);
        long onDisk = store.diskUse(modelId);
        long turn;
        synchronized (lock) {
            if (id != null) {
                return;
            }
            id = modelId;
            phase = Phase.CONNECTING;
            received = Math.min(onDisk, size);
            total = size;
            cancelRequested = false;
            reason = "";
            lastGain = nanos.getAsLong();
            rate.restart();
            turn = ++started;
        }
        problems.remove(modelId);
        changed();
        Thread.ofVirtual().name("viskly-model-download").start(() -> run(modelId));
        Thread.ofVirtual().name("viskly-model-progress").start(() -> watch(modelId, turn));
    }

    /**
     * Stops the download, or the wait for its next attempt. What has arrived stays on disk.
     * The store looks at its flag between two reads, so on a connection that has gone
     * silent this takes effect when the store gives that connection up, not before.
     */
    void cancel() {
        synchronized (lock) {
            if (id == null) {
                return;
            }
            cancelRequested = true;
            if (phase != Phase.CHECKING) {
                phase = Phase.STOPPING;
            }
            lock.notifyAll();
        }
        store.cancel();
        changed();
    }

    private void run(String modelId) {
        int fruitless = 0;
        long size = store.spec(modelId).map(spec -> spec.downloadBytes()).orElse(0L);
        long fetched = 0;
        try {
            while (true) {
                long before = store.diskUse(modelId);
                synchronized (lock) {
                    peak = 0;
                    attemptFrom = 0;
                    firstReport = true;
                }
                ModelDownload[] last = new ModelDownload[1];
                store.download(modelId, update -> {
                    last[0] = update;
                    report(update);
                });
                ModelDownload end = last[0];
                if (end == null || end.state() == ModelDownload.State.IDLE) {
                    return; // cancelled: nothing went wrong, and what arrived is kept
                }
                if (end.state() == ModelDownload.State.DONE) {
                    finish(modelId);
                    return;
                }

                long after = store.diskUse(modelId);
                boolean partial = after > 0 && !store.isInstalled(modelId);
                boolean discarded;
                synchronized (lock) {
                    if (cancelRequested) {
                        return;
                    }
                    discarded = after < peak;
                    fetched += Math.max(0, peak - attemptFrom);
                }
                if (partial && !discarded && size > 0 && fetched > MOST_TIMES_OVER * size) {
                    log.warn("Download of {} given up: {} bytes fetched for a model of {}, "
                            + "the last attempt ended with: {}", modelId, fetched, size, end.message());
                    problems.put(modelId, new Problem(IN_CIRCLES, true, true));
                    return;
                }
                fruitless = after > before ? 0 : fruitless + 1;
                if (!partial || discarded || fruitless >= retryDelays.length) {
                    log.warn("Download of {} stopped: {}", modelId, end.message());
                    problems.put(modelId, new Problem(end.message(), partial));
                    return;
                }
                log.info("Download of {} interrupted ({}), trying again in {} ms",
                        modelId, end.message(), retryDelays[fruitless]);
                if (!pause(retryDelays[fruitless], end.message(), after)) {
                    return;
                }
            }
        } catch (RuntimeException e) {
            // The store reports its failures; this is for what nobody expected, which must
            // not leave a card saying "downloading" for good.
            log.error("Download of {} failed", modelId, e);
            problems.put(modelId, new Problem(e.toString(), store.diskUse(modelId) > 0));
        } finally {
            synchronized (lock) {
                // Not blindly: after a finished download the slot is free while the model
                // loads, and another download may have taken it by now.
                if (modelId.equals(id)) {
                    id = null;
                }
            }
            changed();
        }
    }

    /** From the store, on the download thread, up to once per megabyte. */
    private void report(ModelDownload update) {
        boolean tell;
        boolean again;
        synchronized (lock) {
            again = cancelRequested;
            Phase was = phase;
            long now = nanos.getAsLong();
            if (update.state() == ModelDownload.State.RUNNING
                    || update.state() == ModelDownload.State.VERIFYING) {
                if (phase != Phase.STOPPING) {
                    phase = update.state() == ModelDownload.State.RUNNING
                            ? Phase.RUNNING : Phase.CHECKING;
                }
                if (firstReport) {
                    // Where this attempt starts. Lower than before when the server would
                    // not resume and the file is fetched from its beginning.
                    firstReport = false;
                    attemptFrom = update.received();
                    received = update.received();
                    lastGain = now;
                    rate.restart();
                    rate.sample(now, received);
                } else {
                    advance(update.received(), now);
                }
                peak = Math.max(peak, update.received());
            }
            tell = phase != was || now - lastNotify >= NOTIFY_NANOS;
            if (tell) {
                lastNotify = now;
            }
        }
        if (again) {
            // A cancel pressed before the store had cleared its flag for this attempt
            // would be lost; said again, it is seen at the next read.
            store.cancel();
        }
        if (tell) {
            changed();
        }
    }

    private void advance(long bytes, long now) {
        if (bytes > received) {
            received = bytes;
            lastGain = now;
        }
        rate.sample(now, received);
    }

    /**
     * Once a second while a transfer is going on: the store reports per megabyte, which on
     * a slow line is one report in twenty seconds. That is too coarse for a speed, and it
     * makes a slow transfer look exactly like one that has stopped. The size of what is on
     * disk says both.
     */
    private void watch(String modelId, long turn) {
        try {
            while (true) {
                Thread.sleep(tickMillis);
                boolean running;
                synchronized (lock) {
                    // The turn as well as the model: cancelled and resumed within a second,
                    // the same model is downloading again and has a watcher of its own.
                    if (!modelId.equals(id) || turn != started) {
                        return;
                    }
                    running = phase == Phase.RUNNING && !firstReport;
                }
                if (running) {
                    long bytes = store.diskUse(modelId);
                    synchronized (lock) {
                        if (modelId.equals(id) && phase == Phase.RUNNING && !firstReport) {
                            advance(Math.min(bytes, total), nanos.getAsLong());
                        }
                    }
                }
                changed();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** @return false when the wait was ended by Cancel */
    private boolean pause(long millis, String why, long onDisk) {
        synchronized (lock) {
            phase = Phase.WAITING;
            reason = why;
            received = Math.min(onDisk, total);
            retryAt = nanos.getAsLong() + millis * 1_000_000L;
            rate.restart();
        }
        changed();
        long deadline = System.nanoTime() + millis * 1_000_000L;
        synchronized (lock) {
            try {
                long left;
                while (!cancelRequested && (left = deadline - System.nanoTime()) > 0) {
                    lock.wait(Math.max(1, left / 1_000_000L));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            if (cancelRequested) {
                return false;
            }
            phase = Phase.CONNECTING;
            reason = "";
            lastGain = nanos.getAsLong();
        }
        changed();
        return true;
    }

    /**
     * A finished download is put to use only when nothing is in use: that is the fresh
     * install, where the download was the whole point. With a model already working, a
     * second one arriving must not replace it behind the user's back in the middle of
     * their day; it shows as installed and waits for Use.
     */
    private void finish(String modelId) {
        Optional<InstalledModel> toLoad = engine.activeModel().isEmpty() && !engine.isSwitching()
                && loading == null ? store.installed(modelId) : Optional.empty();
        // Marked as loading before the download is marked as over, so there is no moment
        // in between at which the card says "installed" with a Use button.
        toLoad.ifPresent(model -> loading = model.location());
        synchronized (lock) {
            id = null;
        }
        changed();
        toLoad.ifPresent(this::load);
    }

    // ------------------------------------------------------------------ using and removing

    /**
     * Loads an installed model and makes it the one in use. Ignored while another loads,
     * the one the engine began by itself at startup included: the button that leads here
     * is greyed then, but the press may have been on its way.
     */
    void use(InstalledModel model) {
        if (loading != null || engine.isStarting()) {
            return;
        }
        loading = model.location();
        changed();
        Thread.ofVirtual().name("viskly-model-load").start(() -> load(model));
    }

    /** Blocking. The reason for a failure is kept by the engine, not here. */
    private boolean load(InstalledModel model) {
        loading = model.location();
        changed();
        try {
            return engine.switchTo(model);
        } finally {
            loading = null;
            changed();
        }
    }

    /**
     * @return false when nothing was removed: the model is in use, is not in the store's
     *         folder, or a model is being loaded
     */
    boolean delete(InstalledModel model) {
        // The card greys Delete while a model loads, and the question that follows the
        // button takes as long to answer as the user likes. A load may have begun by then:
        // of this very file, or of another with this one freed to make room and due to be
        // loaded again if that fails.
        if (loading != null || engine.isStarting() || engine.isSwitching()) {
            return false;
        }
        boolean removed = store.delete(model);
        if (removed && !model.custom()) {
            problems.remove(model.id());
        }
        changed();
        return removed;
    }

    /** Removes what an unfinished download left behind. */
    boolean discard(String modelId) {
        synchronized (lock) {
            if (modelId.equals(id)) {
                return false;
            }
        }
        boolean removed = store.delete(modelId);
        problems.remove(modelId);
        changed();
        return removed;
    }

    /**
     * Takes a ggml file the user already has: copies it in, loads it, and removes the copy
     * again if it will not load. A file picked by hand is meant to be used, so unlike a
     * download it is switched to whatever is in use; when that fails the model in use
     * stays, and a copy that cannot work does not stay on disk to be tried at every launch.
     *
     * <p>Only a copy, though. The store does not always make one: picked from inside the
     * models folder, or identical to a file already there, the model it hands back is the
     * file that was there before. Removing that because it would not load would delete
     * the user's own file, so what was in the folder beforehand is noted and left alone.
     */
    void install(Path source) {
        if (installing) {
            return;
        }
        installing = true;
        notice = "";
        changed();
        Thread.ofVirtual().name("viskly-model-install").start(() -> {
            try {
                ModelDownload[] last = new ModelDownload[1];
                Set<Path> before = store.installed().stream()
                        .map(model -> place(model.location())).collect(Collectors.toSet());
                Optional<InstalledModel> copy = store.install(source, update -> last[0] = update);
                if (copy.isEmpty()) {
                    notice = last[0] == null ? "That file could not be added." : last[0].message();
                    return;
                }
                if (!load(copy.get())) {
                    String why = engine.lastFailure().map(SpeechEngine.LoadFailure::reason)
                            .orElse("It would not load.");
                    boolean made = !before.contains(place(copy.get().location()));
                    boolean removed = made && store.delete(copy.get());
                    // By the name it has in the folder, which need not be the name it
                    // came with: the store renames rather than overwrite.
                    notice = copy.get().name() + (made ? " was not added. "
                            : " was in the models folder already and would not load. ") + why
                            + (removed ? " The copy has been removed." : "")
                            + engine.activeModel().map(model -> " " + model.name()
                            + " is still in use.").orElse("");
                }
            } catch (RuntimeException e) {
                log.error("Could not install {}", source, e);
                notice = source.getFileName() + " was not added: " + e;
            } finally {
                installing = false;
                changed();
            }
        });
    }

    private static Path place(Path file) {
        return file.toAbsolutePath().normalize();
    }

    private void changed() {
        try {
            listener.run();
        } catch (RuntimeException e) {
            log.warn("The model listener failed", e);
        }
    }
}
