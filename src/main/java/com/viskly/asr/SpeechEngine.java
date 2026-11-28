// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.asr;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.viskly.config.VisklyProperties;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelStore;

/**
 * The engine in use, whichever runtime that is. The session and the interface depend on
 * this and never on a concrete engine, so switching models does not reach them.
 *
 * <p>It owns the one model in memory. {@link #switchTo} replaces it without a restart and
 * is the only way a model becomes the one in use; the choice is written to the settings
 * after the load has succeeded, never before, so a file that will not load cannot come
 * back at the next launch.
 *
 * <p><b>Startup.</b> The model the settings name is loaded on a thread of its own, begun
 * by {@link #afterPropertiesSet} and not waited for. Loading inside the bean's
 * initialisation held the whole context back for as long as the model took, and the menu
 * bar icon and the shortcut are only set up once the context is: one to three seconds
 * with nothing on screen, on a machine at rest (docs/performance.md). Until that load is
 * over {@link #isStarting} is true and {@link #isReady} false, so a press of the shortcut
 * is refused the way it is with no model, and nothing is recorded that might then have no
 * model to go to.
 *
 * <p><b>Threads.</b> {@link #switchTo} and {@link #reload} block for as long as a model
 * takes to load, a few seconds, and must not be called on the event thread.
 * They may be called from any other, and at the same time as anything else here:
 * <ul>
 *   <li>a switch waits for a transcription in flight to finish, then holds everything else
 *       off until it is over;</li>
 *   <li>a transcription asked for during a switch waits for it and is done by whichever
 *       model is in use afterwards, so a dictation released at that moment is not lost;</li>
 *   <li>{@link #isReady} stays true during a switch, so the key still records;</li>
 *   <li>two switches run one after the other, in the order they asked.</li>
 * </ul>
 */
@Component
public class SpeechEngine implements InitializingBean, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SpeechEngine.class);

    /**
     * Two models whose estimates add up to more than this are never in memory together:
     * the old one is freed before the new one loads. Parakeet alone is 1.6 GB, and holding
     * it beside large-v3-turbo for the length of a switch is how an 8 GB Mac starts
     * swapping. Below it the new model loads first, so a failed load costs nothing; that
     * is the case only between the small models.
     */
    static final int SIDE_BY_SIDE_MEGABYTES = 1024;

    /** Turns a model on disk into a loaded engine. The seam the tests replace. */
    @FunctionalInterface
    public interface Loader {
        TranscriptionEngine load(InstalledModel model) throws ModelLoadException;
    }

    /**
     * A model that would not load, and why, in a sentence fit for the settings window.
     * Kept until a later load succeeds.
     */
    public record LoadFailure(InstalledModel model, String reason) {
    }

    private final ModelStore store;
    private final Loader loader;
    // Fair, so a switch queued behind a transcription is not overtaken by the next one.
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);
    private final AtomicInteger switching = new AtomicInteger();

    // Written under the write lock; volatile for the getters, which take no lock so the
    // window never waits on a load to draw itself.
    private volatile TranscriptionEngine engine;
    private volatile InstalledModel active;
    private volatile LoadFailure failure;
    /** True from the moment the startup load is decided on until it has loaded or failed. */
    private volatile boolean starting;
    private volatile Thread startup;
    /** Written under the write lock. Once set no model is loaded any more; see {@link #destroy}. */
    private volatile boolean closed;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    // Marked because of the second constructor, which tests use; see Settings.
    @Autowired
    public SpeechEngine(ModelStore store, VisklyProperties props) {
        this(store, model -> switch (model.runtime()) {
            case WHISPER_CPP -> WhisperCppEngine.load(model.location(), props);
            case SHERPA_ONNX -> SherpaOnnxEngine.load(model, props.effectiveThreads());
        });
    }

    public SpeechEngine(ModelStore store, Loader loader) {
        this.store = store;
        this.loader = loader;
    }

    /**
     * Loads the model the settings name, if it is on disk. Missing is not an error here: a
     * fresh install has no model yet, and dying at startup would leave the user with an
     * application that shows nothing at all and explains nothing. The settings window
     * offers the download instead.
     */
    @Override
    public void afterPropertiesSet() {
        if (store.selected().isEmpty()) {
            log.warn("No model loaded: dictation stays off until one is downloaded or chosen");
            return;
        }
        starting = true;
        try {
            // A platform thread, not a virtual one. The load is one native call that
            // lasts seconds: a virtual thread would be pinned to its carrier for all of
            // it and gain nothing, and whisper.cpp and ONNX Runtime get the stack the
            // bundle sets for platform threads (-Xss4m). It also has a name of its own in
            // a crash report, which is all a native crash leaves behind. A daemon, so a
            // load that hangs cannot keep a quitting application alive.
            startup = Thread.ofPlatform().name("viskly-model-load").daemon().start(this::loadAtStartup);
        } catch (RuntimeException | Error e) {
            // No thread to be had. Late is better than never: load it here, as before.
            log.warn("Could not start a thread for the model, loading it before anything else", e);
            loadAtStartup();
        }
    }

    private void loadAtStartup() {
        try {
            if (!reload()) {
                log.warn("No model loaded: dictation stays off until one is downloaded or chosen");
            }
        } catch (RuntimeException | Error e) {
            // switchTo turns every failure it knows into a LoadFailure. This is for the
            // one it does not: with nobody waiting on this thread, it would end unseen.
            log.error("Loading the model at startup failed", e);
        } finally {
            starting = false;
            changed();
        }
    }

    /** For tests: the startup load has loaded or failed when this returns. */
    void awaitStartup() throws InterruptedException {
        Thread loading = startup;
        if (loading != null) {
            loading.join();
        }
    }

    /**
     * True when a dictation can be taken: a model is loaded, or another is being switched
     * to right now and the recording will wait for it. False while the first model is
     * still loading at startup; see {@link #isStarting}.
     */
    public boolean isReady() {
        return engine != null || (switching.get() > 0 && !starting);
    }

    /**
     * True while a model is being loaded, at startup or by a switch; for the window to
     * show that it is busy.
     */
    public boolean isSwitching() {
        return switching.get() > 0;
    }

    /**
     * True from startup until the model the settings name has loaded or failed to; false
     * from the beginning when they name none that is on disk. While it is true dictation
     * is refused although a model is on its way: "loading", not "missing", is the thing
     * to tell the user. Afterwards {@link #isReady}, {@link #activeModel} and
     * {@link #lastFailure} say how it went.
     */
    public boolean isStarting() {
        return starting;
    }

    /**
     * Called, on whichever thread, whenever what {@link #isReady}, {@link #isSwitching},
     * {@link #isStarting}, {@link #activeModel} or {@link #lastFailure} answer may have
     * changed: a load began, ended or failed, or the model was freed. The startup load
     * ends on a thread nobody waits for, and without this nothing would learn of it.
     * The listener must not block and must not call back into a load.
     */
    public void onChange(Runnable listener) {
        listeners.add(listener);
    }

    private void changed() {
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (RuntimeException e) {
                log.warn("A listener to the engine failed", e);
            }
        }
    }

    /** What is in memory, for the interface. Empty when nothing is. */
    public Optional<InstalledModel> activeModel() {
        return Optional.ofNullable(active);
    }

    /** Why the last attempt to load a model failed; empty once a load has succeeded since. */
    public Optional<LoadFailure> lastFailure() {
        return Optional.ofNullable(failure);
    }

    /**
     * @return the recognised text; empty when the model ran and recognised nothing
     * @throws TranscriptionFailed when the model could not be run, or there is none. The
     *                             second happens to a dictation recorded during a switch
     *                             that then failed with the previous model already freed:
     *                             the key recorded in good faith, and "Nothing heard"
     *                             would put the blame on the speaker.
     */
    public String transcribe(float[] samples, TranscriptionEngine.Request request) {
        lock.readLock().lock();
        try {
            TranscriptionEngine current = engine;
            if (current == null) {
                throw new TranscriptionFailed(failure == null
                        ? "no speech model is loaded"
                        : "no speech model is loaded: " + failure.reason());
            }
            try {
                return current.transcribe(samples, request);
            } catch (TranscriptionFailed e) {
                throw e;
            } catch (RuntimeException | LinkageError e) {
                // The engines turn these into TranscriptionFailed themselves. This is for
                // the one that does not: an Error out of a native call must not be what
                // ends the thread a dictation runs on.
                log.error("The speech runtime failed on {} samples", samples.length, e);
                throw new TranscriptionFailed("the speech runtime failed: " + e, e);
            }
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Loads the model with this catalogue id and makes it the one in use.
     *
     * @return false when it is not installed or did not load; see {@link #lastFailure}
     */
    public boolean switchTo(String id) {
        Optional<InstalledModel> model = store.installed(id);
        if (model.isEmpty()) {
            log.warn("Model {} is not installed, staying with {}", id, name(active));
            return false;
        }
        return switchTo(model.get());
    }

    /**
     * Loads a model and makes it the one in use, from the next dictation on and at the
     * next launch. Blocking; see the class comment for what may run beside it.
     *
     * <p>If it does not load, the model that was in use stays in use, the settings are not
     * touched, and {@link #lastFailure} says why. When the two together would be too much
     * memory the old one has been freed by then and is loaded again, which takes as long
     * as loading it did the first time.
     *
     * @return true when {@code next} is now the model in use
     */
    public boolean switchTo(InstalledModel next) {
        switching.incrementAndGet();
        changed();
        lock.writeLock().lock();
        try {
            if (closed) {
                // The application is quitting and destroy() has been through. A model
                // loaded now would never be freed, and the process would be torn down
                // around a native load still running.
                return false;
            }
            InstalledModel previous = active;
            TranscriptionEngine old = engine;
            if (old != null && previous != null && previous.location().equals(next.location())) {
                return true;
            }
            boolean freeFirst = old != null
                    && previous.ramMegabytes() + next.ramMegabytes() > SIDE_BY_SIDE_MEGABYTES;
            if (freeFirst) {
                release(old, previous);
            }

            TranscriptionEngine loaded;
            try {
                loaded = load(next);
            } catch (ModelLoadException e) {
                failure = new LoadFailure(next, e.getMessage());
                log.error("Could not load {} from {}: {}", next.name(), next.location(), e.getMessage());
                if (freeFirst) {
                    restore(previous);
                }
                return false;
            }
            if (old != null && !freeFirst) {
                release(old, previous);
            }
            engine = loaded;
            active = next;
            failure = null;
            store.activated(next);
            return true;
        } finally {
            lock.writeLock().unlock();
            switching.decrementAndGet();
            changed();
        }
    }

    /**
     * Loads the model the settings name when nothing is loaded: at startup, and after a
     * download or a repair of its file. A model that is loaded is left alone.
     *
     * @return true when a model is in use afterwards
     */
    public boolean reload() {
        if (engine != null) {
            return true;
        }
        Optional<InstalledModel> selected = store.selected();
        return selected.isPresent() && switchTo(selected.get());
    }

    private TranscriptionEngine load(InstalledModel model) throws ModelLoadException {
        // The store refuses to delete what is being read here: a model of several files
        // deleted half way through its load fails in a way nobody could explain.
        store.loading(model);
        try {
            return loader.load(model);
        } catch (RuntimeException | LinkageError e) {
            // The engines catch these themselves. This is for the one that does not: a
            // model failing to load must never be what stops the application starting.
            throw new ModelLoadException("The speech runtime could not start: " + e, e);
        } finally {
            store.loading(null);
        }
    }

    private void release(TranscriptionEngine old, InstalledModel model) {
        engine = null;
        active = null;
        store.activated(null);
        try {
            old.close();
        } catch (RuntimeException | LinkageError e) {
            log.warn("Closing {} failed", name(model), e);
        }
    }

    /** After a failed switch that had to free the working model first. */
    private void restore(InstalledModel previous) {
        try {
            engine = load(previous);
            active = previous;
            store.activated(previous);
            log.info("Back on {}", previous.name());
        } catch (ModelLoadException e) {
            log.error("Could not load {} again either: {}", previous.name(), e.getMessage());
        }
    }

    private static String name(InstalledModel model) {
        return model == null ? "no model" : model.name();
    }

    /**
     * Waits for a transcription in flight: freeing a model under a native call crashes.
     * And for a load in flight, the one begun at startup included, which holds the same
     * lock: quitting while the model is still loading frees it once it has loaded, rather
     * than leaving a native call running in a process that is being taken down. A load
     * that has not reached the lock yet finds {@code closed} set and does not begin.
     */
    @Override
    public void destroy() {
        lock.writeLock().lock();
        try {
            closed = true;
            if (engine != null) {
                release(engine, active);
            }
        } finally {
            lock.writeLock().unlock();
        }
        changed();
    }
}
