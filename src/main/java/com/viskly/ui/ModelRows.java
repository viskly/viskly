// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.viskly.asr.SpeechEngine;
import com.viskly.model.InstalledModel;
import com.viskly.model.ModelSpec;
import com.viskly.model.ModelStore;

/**
 * What the Models section says, worked out from the store, the engine and the activity,
 * with no widget involved: one {@link Row} per model with its state, its wording and the
 * buttons that make sense in that state.
 *
 * <p>Kept apart from the painting because this is where the mistakes that matter would
 * be: a card that says "Failed" over a download that Resume would finish, a Delete button
 * on the model in use, "still in use" about a model that is not. Those are checked by
 * tests that need no screen.
 */
final class ModelRows {

    /** No progress bar. */
    static final float NO_BAR = -1f;
    /** A bar with nothing to count: connecting, checking, loading. */
    static final float SWEEP = -2f;

    private ModelRows() {
    }

    enum State {
        ACTIVE, LOADING, INSTALLED, LOAD_FAILED,
        CONNECTING, DOWNLOADING, CHECKING, RECONNECTING, STOPPING,
        /** A download that failed with part of the model kept: Resume finishes it. */
        INTERRUPTED,
        /** A download that failed with nothing to continue from. */
        FAILED,
        /** Part of the model is on disk and nothing is wrong: cancelled, or from last time. */
        PAUSED,
        NOT_INSTALLED
    }

    /** The colour a state is drawn in. */
    enum Tone { OK, BUSY, BAD, QUIET }

    enum Action {
        DOWNLOAD("Download"), RESUME("Resume"), RETRY("Try again"), CANCEL("Cancel"),
        USE("Use"), RELOAD("Try again"), DELETE("Delete"), DISCARD("Delete");

        private final String label;

        Action(String label) {
            this.label = label;
        }

        String label() {
            return label;
        }

        /** Starts a transfer, so it has to wait while another one runs. */
        boolean downloads() {
            return this == DOWNLOAD || this == RESUME || this == RETRY;
        }
    }

    /**
     * One card.
     *
     * @param key       stable for as long as the model is listed: the catalogue id, or the
     *                  path of a file the user added
     * @param id        the catalogue id; empty for a file the user added
     * @param installed the model on disk, or null while it is not
     * @param onDisk    bytes this model occupies, an unfinished download included
     * @param progress  0 to 1, {@link #NO_BAR} or {@link #SWEEP}
     * @param actions   the main one first
     * @param primary   the main action is what this screen is waiting for
     * @param blocked   why the main action cannot be pressed right now; empty when it can.
     *                  The button stays where it is, greyed: a card that loses its button
     *                  for two seconds lays its text out again twice.
     */
    record Row(String key, String id, InstalledModel installed, String name, String goodFor,
               List<String> facts, State state, Tone tone, String badge, String status,
               long onDisk, float progress, List<Action> actions, boolean primary,
               String blocked) {

        Row asPrimary() {
            return new Row(key, id, installed, name, goodFor, facts, state, tone, badge, status,
                    onDisk, progress, actions, true, blocked);
        }
    }

    /** The heading of the section and the line under it. */
    record Summary(String heading, Tone tone, String line) {
    }

    /** The line at the foot of the sidebar: whether a dictation would work, and if not, why. */
    record Dictation(String text, Tone tone) {
    }

    // ------------------------------------------------------------------ the cards

    /** The model in use first, then what is installed, then the rest in catalogue order. */
    static List<Row> rows(ModelStore store, SpeechEngine engine, ModelActivity activity) {
        Optional<InstalledModel> active = engine.activeModel();
        Optional<ModelActivity.Transfer> transfer = activity.transfer();
        Path loading = activity.loading().orElse(null);
        Optional<SpeechEngine.LoadFailure> failure = engine.lastFailure();
        List<InstalledModel> installed = store.installed();

        List<Row> rows = new ArrayList<>();
        for (ModelSpec spec : store.catalogue()) {
            InstalledModel here = installed.stream()
                    .filter(model -> model.id().equals(spec.id())).findFirst().orElse(null);
            rows.add(here != null
                    ? onDisk(here, spec, store, active, loading, failure)
                    : toFetch(spec, store, activity, transfer));
        }
        for (InstalledModel model : installed) {
            if (model.custom()) {
                rows.add(onDisk(model, null, store, active, loading, failure));
            }
        }
        rows.sort(Comparator.comparingInt(ModelRows::rank)); // stable: the order above within a rank

        // With nothing in use there is one thing to do on this screen, and the first card
        // that can do it carries the one bright button: Use for a model already here,
        // Download for the recommended one on a fresh install.
        if (active.isEmpty() && loading == null && transfer.isEmpty() && !engine.isSwitching()) {
            for (int i = 0; i < rows.size(); i++) {
                Row row = rows.get(i);
                if (!row.actions().isEmpty() && row.actions().getFirst() != Action.CANCEL
                        && row.blocked().isEmpty()) {
                    rows.set(i, row.asPrimary());
                    break;
                }
            }
        }
        return rows;
    }

    private static int rank(Row row) {
        return switch (row.state()) {
            case ACTIVE -> 0;
            case LOADING -> 1;
            case INSTALLED, LOAD_FAILED -> 2;
            default -> 3;
        };
    }

    private static Row onDisk(InstalledModel model, ModelSpec spec, ModelStore store,
                              Optional<InstalledModel> active, Path loading,
                              Optional<SpeechEngine.LoadFailure> failure) {
        boolean inUse = active.filter(a -> a.location().equals(model.location())).isPresent();
        boolean isLoading = model.location().equals(loading);
        boolean failed = !inUse && !isLoading && failure
                .filter(f -> f.model().location().equals(model.location())).isPresent();
        // The store refuses to delete a file outside its folder: a path somebody wrote into
        // the settings by hand is theirs. No button is better than one that does nothing.
        boolean deletable = !model.custom()
                || store.directory().equals(model.location().toAbsolutePath().normalize().getParent());
        // One load at a time; the engine would queue a second, and two cards saying
        // "loading" is not something anybody asked for.
        boolean busy = loading != null;

        State state;
        Tone tone;
        String badge;
        String status = "";
        float progress = NO_BAR;
        List<Action> actions = new ArrayList<>();
        if (inUse) {
            state = State.ACTIVE;
            tone = Tone.OK;
            badge = "ACTIVE";
        } else if (isLoading) {
            state = State.LOADING;
            tone = Tone.BUSY;
            badge = "LOADING";
            status = "Loading into memory. A dictation made in the meantime waits for it.";
            progress = SWEEP;
        } else if (failed) {
            state = State.LOAD_FAILED;
            tone = Tone.BAD;
            badge = "DID NOT LOAD";
            // A failed switch leaves the model that was in use where it was. Saying so is
            // the difference between "it broke" and "nothing changed".
            status = sentence(failure.get().reason()) + " "
                    + active.map(a -> a.name() + " is still in use.").orElse("No model is in use.");
            actions.add(Action.RELOAD);
        } else {
            state = State.INSTALLED;
            tone = Tone.QUIET;
            badge = "INSTALLED";
            actions.add(Action.USE);
        }
        if (!inUse && !isLoading && deletable) {
            actions.add(Action.DELETE);
        }

        List<String> facts = new ArrayList<>();
        if (spec != null) {
            facts.add(spec.languages());
            facts.add(size(model.bytes()) + " on disk");
            facts.add("about " + memory(model.ramMegabytes()) + " of memory");
            facts.add(spec.licence() + " licence");
        } else {
            facts.add(size(model.bytes()) + " on disk");
            facts.add("about " + memory(model.ramMegabytes()) + " of memory, estimated");
            facts.add(tilde(model.location().getParent()));
        }
        return new Row(spec != null ? spec.id() : model.location().toString(), model.id(), model,
                spec != null ? spec.name() : ownName(model),
                spec != null ? spec.goodFor()
                        : "A file you added. Viskly knows its size, not what it was trained on.",
                facts, state, tone, badge, status, model.bytes(), progress, actions, false,
                busy && !actions.isEmpty() && actions.getFirst() != Action.DELETE
                        ? "Another model is being loaded." : "");
    }

    private static Row toFetch(ModelSpec spec, ModelStore store, ModelActivity activity,
                               Optional<ModelActivity.Transfer> transfer) {
        long total = spec.downloadBytes();
        long kept = Math.min(store.diskUse(spec.id()), total);
        Optional<ModelActivity.Transfer> mine = transfer.filter(t -> t.id().equals(spec.id()));
        Optional<ModelActivity.Problem> problem = activity.problem(spec.id());
        String blocked = transfer.isPresent() && mine.isEmpty()
                ? "Another download is running. They go one at a time." : "";

        State state;
        Tone tone;
        String badge;
        String status = "";
        float progress = NO_BAR;
        List<Action> actions = new ArrayList<>();
        if (mine.isPresent()) {
            ModelActivity.Transfer t = mine.get();
            float fraction = t.total() <= 0 ? 0f : (float) ((double) t.received() / t.total());
            tone = Tone.BUSY;
            switch (t.phase()) {
                case CONNECTING -> {
                    state = State.CONNECTING;
                    badge = "CONNECTING";
                    status = t.received() > 0
                            ? "Resuming from " + of(t.received(), t.total()) + "."
                            : "Asking for " + size(t.total()) + ".";
                    progress = SWEEP;
                    actions.add(Action.CANCEL);
                }
                case RUNNING -> {
                    state = State.DOWNLOADING;
                    badge = "DOWNLOADING " + percent(t.received(), t.total()) + "%";
                    status = running(t);
                    progress = fraction;
                    actions.add(Action.CANCEL);
                }
                case CHECKING -> {
                    state = State.CHECKING;
                    badge = "CHECKING";
                    status = "Checking what arrived against the checksum.";
                    progress = SWEEP;
                    actions.add(Action.CANCEL);
                    blocked = "Everything has arrived; there is nothing left to stop.";
                }
                case WAITING -> {
                    state = State.RECONNECTING;
                    badge = "RECONNECTING";
                    status = interruption(t.reason()) + " Trying again in " + t.retryInSeconds()
                            + " s. " + of(t.received(), t.total()) + " are kept.";
                    progress = fraction;
                    actions.add(Action.CANCEL);
                }
                default -> {
                    state = State.STOPPING;
                    badge = "STOPPING";
                    status = "Stopping. A connection that has gone silent can take a minute "
                            + "to let go. What has arrived is kept.";
                    progress = SWEEP;
                    actions.add(Action.CANCEL);
                    blocked = "Already stopping.";
                }
            }
        } else if (problem.isPresent() && problem.get().resumable() && kept > 0) {
            // Not "failed": the bytes are here and one press continues from them. The
            // store's sentence says what happened; the rest says what is not lost.
            state = State.INTERRUPTED;
            tone = Tone.BUSY;
            badge = "INTERRUPTED";
            status = interruption(problem.get().message()) + " " + of(kept, total)
                    + " are on disk, and Resume continues from there.";
            progress = (float) ((double) kept / total);
            actions.add(Action.RESUME);
            actions.add(Action.DISCARD);
        } else if (problem.isPresent()) {
            state = State.FAILED;
            tone = Tone.BAD;
            badge = "FAILED";
            status = failure(problem.get().message());
            actions.add(Action.RETRY);
        } else if (kept > 0) {
            state = State.PAUSED;
            tone = Tone.QUIET;
            badge = "PAUSED " + percent(kept, total) + "%";
            status = of(kept, total) + " are on disk. Resume continues where it stopped.";
            progress = (float) ((double) kept / total);
            actions.add(Action.RESUME);
            actions.add(Action.DISCARD);
        } else {
            state = State.NOT_INSTALLED;
            tone = Tone.QUIET;
            badge = "NOT INSTALLED";
            actions.add(Action.DOWNLOAD);
        }

        List<String> facts = List.of(spec.languages(), size(total) + " download",
                "about " + memory(spec.ramMegabytes()) + " of memory", spec.licence() + " licence");
        return new Row(spec.id(), spec.id(), null, spec.name(), spec.goodFor(), facts, state, tone,
                badge, status, kept, progress, actions, false,
                mine.isPresent() || !actions.isEmpty() && actions.getFirst().downloads() ? blocked : "");
    }

    private static String running(ModelActivity.Transfer t) {
        StringBuilder line = new StringBuilder(of(t.received(), t.total()));
        if (t.quietSeconds() >= 5) {
            // Said as what is seen, not as a verdict: the store waits a minute before it
            // gives a silent connection up, and until then this may still come back.
            line.append("  ·  no data for ").append(t.quietSeconds()).append(" s");
            return line.toString();
        }
        String speed = TransferRate.speed(t.bytesPerSecond());
        if (!speed.isEmpty()) {
            line.append("  ·  ").append(speed);
            String left = TransferRate.remaining(t.bytesPerSecond(), t.total() - t.received());
            if (!left.isEmpty()) {
                line.append("  ·  ").append(left);
            }
        }
        return line.toString();
    }

    // ------------------------------------------------------------------ the section

    static Summary summary(ModelStore store, SpeechEngine engine, ModelActivity activity) {
        List<InstalledModel> installed = store.installed();
        long bytes = installed.stream().mapToLong(InstalledModel::bytes).sum();
        long unfinished = 0;
        for (ModelSpec spec : store.catalogue()) {
            if (installed.stream().noneMatch(model -> model.id().equals(spec.id()))) {
                unfinished += store.diskUse(spec.id());
            }
        }
        String folder = tilde(store.directory());
        String line;
        if (installed.isEmpty()) {
            line = "Nothing is installed yet. A model is downloaded once, checked against its "
                    + "checksum and kept in " + folder + ". Nothing you dictate leaves this Mac.";
        } else {
            line = installed.size() + " installed, " + size(bytes) + " in " + folder
                    + (unfinished > 0 ? ", and " + size(unfinished) + " of an unfinished download" : "")
                    + ". Switching takes a few seconds and no restart.";
        }

        if (engine.activeModel().isPresent()) {
            return new Summary("Ready", Tone.OK, line);
        }
        if (engine.isSwitching() || activity.loading().isPresent()) {
            return new Summary("Loading", Tone.BUSY, line);
        }
        if (activity.transfer().isPresent()) {
            return new Summary("Downloading", Tone.BUSY, line);
        }
        if (engine.lastFailure().isPresent()) {
            return new Summary("It did not load", Tone.BAD, line);
        }
        return new Summary(installed.isEmpty() ? "No model yet" : "None in use", Tone.BAD, line);
    }

    /**
     * Missing, loading and failed are three different things to do about it (download one,
     * wait, look at the Models section for the reason), so the sidebar tells them apart.
     * Short on purpose: the line has about 24 characters before it is cut.
     */
    static Dictation dictation(ModelStore store, SpeechEngine engine, ModelActivity activity,
                               boolean shortcutActive, String keyLabel) {
        if (engine.activeModel().isPresent()) {
            return shortcutActive
                    ? new Dictation("Listening on " + keyLabel, Tone.OK)
                    : new Dictation("Off: the shortcut is not installed", Tone.BAD);
        }
        if (engine.isSwitching() || activity.loading().isPresent()) {
            return new Dictation("Loading the model", Tone.BUSY);
        }
        if (activity.transfer().isPresent()) {
            return new Dictation("Off: still downloading", Tone.BUSY);
        }
        if (engine.lastFailure().isPresent()) {
            return new Dictation("Off: model did not load", Tone.BAD);
        }
        return new Dictation(store.installed().isEmpty()
                ? "Off: no model installed" : "Off: no model in use", Tone.BAD);
    }

    // ------------------------------------------------------------------ wording

    /**
     * The store's reason for a failed download, as it stands when it is one of its own
     * sentences. What it passes on from the JDK is "ConnectException: null" and the like,
     * which is turned into the thing a person can check.
     */
    static String failure(String message) {
        if (message == null || message.isBlank()) {
            return "The download did not finish.";
        }
        int colon = message.indexOf(':');
        String kind = colon > 0 ? message.substring(0, colon) : message;
        if (!kind.matches("\\w+(Exception|Error)")) {
            return sentence(message);
        }
        if (kind.contains("Connect") && !kind.contains("Timeout")
                || kind.contains("UnresolvedAddress") || kind.contains("UnknownHost")
                || kind.contains("NoRouteToHost")) {
            return "The download server could not be reached. Check the connection.";
        }
        if (kind.contains("Timeout")) {
            return "The download server did not answer in time.";
        }
        String detail = colon > 0 ? message.substring(colon + 1).strip() : "";
        return "The download stopped (" + kind
                + (detail.isEmpty() || detail.equals("null") ? "" : ": " + detail) + ").";
    }

    /**
     * The same, for a download that can be continued. The store ends those with "Starting
     * again resumes where it stopped", which is true and names no button; the card says
     * the same thing with the button it has, so the store's advice is not repeated beside it.
     */
    static String interruption(String message) {
        return failure(message == null ? null : message.replace(STORE_ADVICE, "").strip());
    }

    private static final String STORE_ADVICE = "Starting again resumes where it stopped.";

    private static String sentence(String text) {
        String trimmed = text.strip();
        return trimmed.endsWith(".") || trimmed.endsWith("!") || trimmed.endsWith("?")
                ? trimmed : trimmed + ".";
    }

    /**
     * In decimal units, the way the catalogue's sizes are quoted in docs/models.md and by
     * Finder: 574 MB there must not be 547 MB here.
     */
    static String size(long bytes) {
        if (bytes < 999_500_000L) {
            return Math.max(bytes > 0 ? 1 : 0, Math.round(bytes / 1e6)) + " MB";
        }
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1e9);
    }

    /** "241 of 574 MB": both in the unit of the total, so the two can be compared. */
    static String of(long part, long whole) {
        if (whole < 999_500_000L) {
            return Math.round(part / 1e6) + " of " + size(whole);
        }
        return String.format(Locale.ROOT, "%.2f of %.2f GB", part / 1e9, whole / 1e9);
    }

    static String memory(int megabytes) {
        return megabytes < 1000 ? megabytes + " MB"
                : String.format(Locale.ROOT, "%.1f GB", megabytes / 1000.0);
    }

    /** Never 100 before the checksum has agreed. */
    static int percent(long part, long whole) {
        return whole <= 0 ? 0 : (int) Math.max(0, Math.min(99, part * 100 / whole));
    }

    /** An absolute path to a home directory is noise; the tilde is what people read. */
    static String tilde(Path path) {
        if (path == null) {
            return "";
        }
        String home = System.getProperty("user.home");
        String text = path.toString();
        return home != null && text.startsWith(home) ? "~" + text.substring(home.length()) : text;
    }

    /** A file from disk is named by its file, the only thing known about it for certain. */
    private static String ownName(InstalledModel model) {
        return model.name().replaceFirst("^ggml-", "").replaceFirst("\\.bin$", "");
    }
}
