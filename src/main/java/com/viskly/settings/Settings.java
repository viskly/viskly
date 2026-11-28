// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.settings;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.viskly.config.VisklyProperties;
import com.viskly.hotkey.ModifierKey;

/**
 * The settings a user can change, held in memory and mirrored to
 * {@code ~/.viskly/config.properties}.
 *
 * <p>This exists because {@code application.yml} lives inside the jar. In a packaged
 * application it is not editable at all, so without a writable copy somewhere the
 * settings window would have nothing to save and the shortcut could never be changed
 * without a rebuild.
 *
 * <p>Values here are read live rather than bound once at startup, so most changes take
 * effect on the next dictation instead of the next launch. The shortcut is the exception:
 * changing it re-registers the system event tap, which {@code DictationSession} does when
 * it is told about the change.
 */
@Component
public class Settings {

    private static final Logger log = LoggerFactory.getLogger(Settings.class);

    /** The ceiling the settings window offers; anything longer is a typo, not a preference. */
    private static final int MAX_RESTORE_DELAY_MILLIS = 5000;

    private final Path file;
    private final Properties defaults = new Properties();
    private final Properties values = new Properties();
    private final List<Consumer<Settings>> listeners = new CopyOnWriteArrayList<>();

    // Marked because of the second constructor, which tests use: with two and no marker,
    // Spring looks for a no-argument one and fails the whole startup without it.
    @Autowired
    public Settings(VisklyProperties props) {
        this(props, Path.of(System.getProperty("user.home"), ".viskly", "config.properties"));
    }

    Settings(VisklyProperties props, Path file) {
        this.file = file;

        // Defaults come from the bundled application.yml, so a fresh install behaves the
        // same as it did before this file existed.
        defaults.setProperty("hotkey", props.hotkey().key());
        defaults.setProperty("language", props.language());
        defaults.setProperty("inject.enabled", String.valueOf(props.inject().enabled()));
        defaults.setProperty("inject.restoreDelayMillis", String.valueOf(props.inject().restoreDelayMillis()));
        defaults.setProperty("ui.indicatorBottomMargin", String.valueOf(props.ui().indicatorBottomMargin()));
        defaults.setProperty("history.enabled", "true");
        defaults.setProperty("model.path", props.modelPath().toString());
        defaults.setProperty("model.id", "");
        defaults.setProperty("microphone", "");
        defaults.setProperty("handsfree.enabled", "true");
        defaults.setProperty("text.removeFillers", "false");
        defaults.setProperty("history.retentionDays", "0");
        values.putAll(defaults);

        load();
    }

    /**
     * The file says "safe to edit by hand", so whatever is in it must not stop the
     * application. A malformed unicode escape (a backslash-u followed by something other than
     * four hex digits) used to throw out of {@code Properties.load} and
     * take the whole context down with no window and no icon; an unknown shortcut name
     * reached {@code ModifierKey.valueOf} in the menu bar icon and the settings window,
     * leaving the user no way in and no way to quit. Either now falls back to the default.
     * So does a model path that is no path at all: a NUL in it made {@code Path.of} throw
     * inside the model store, during the engine's startup, with the same result.
     */
    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        Properties saved = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            saved.load(in);
        } catch (IOException | IllegalArgumentException e) {
            log.warn("Could not read {}, falling back to defaults", file, e);
            return;
        }
        // Only keys we know about are taken. A stale key from an older version is ignored
        // rather than carried forward as a setting nothing reads.
        for (String key : defaults.stringPropertyNames()) {
            String v = saved.getProperty(key);
            if (v != null) {
                values.setProperty(key, v.strip());
            }
        }
        if (!ModifierKey.isKnown(values.getProperty("hotkey"))) {
            log.warn("Unknown shortcut '{}' in {}, using {}", values.getProperty("hotkey"), file,
                    defaults.getProperty("hotkey"));
            values.setProperty("hotkey", defaults.getProperty("hotkey"));
        }
        if (!isLanguage(values.getProperty("language"))) {
            if (!values.getProperty("language").isBlank()) {
                log.warn("The language in {} is not a language code, using {}", file,
                        defaults.getProperty("language"));
            }
            values.setProperty("language", defaults.getProperty("language"));
        }
        if (values.getProperty("model.path").isBlank()) {
            values.setProperty("model.path", defaults.getProperty("model.path"));
        } else if (path(values.getProperty("model.path")) == null) {
            log.warn("The model path in {} is not a path, using {}", file, defaults.getProperty("model.path"));
            values.setProperty("model.path", defaults.getProperty("model.path"));
        }
        // Names, compared and shown but never opened as files. A control character in one
        // can only be an accident of editing, and it would travel into native calls.
        values.setProperty("microphone", printable(values.getProperty("microphone")));
        values.setProperty("model.id", printable(values.getProperty("model.id")));
        log.info("Settings loaded from {}", file);
    }

    public synchronized void save() {
        try {
            Files.createDirectories(file.getParent());
            // Written beside the real file and moved over it, so a crash mid-write leaves
            // the previous settings rather than an empty file.
            Path next = file.resolveSibling(file.getFileName() + ".new");
            try (OutputStream out = Files.newOutputStream(next)) {
                values.store(out, "Viskly settings. Edited by the settings window; safe to edit by hand.");
            }
            Files.move(next, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            log.info("Settings saved to {}", file);
        } catch (IOException e) {
            log.error("Could not write {}", file, e);
        }
        listeners.forEach(listener -> listener.accept(this));
    }

    /**
     * Called after every save. The session re-registers the shortcut here, the menu bar item
     * renames the key in its hint. A single slot used to hold one listener, so whichever
     * registered second silently switched the other off.
     */
    public void onChange(Consumer<Settings> listener) {
        listeners.add(listener);
    }

    /** Always a name {@link ModifierKey#valueOf} accepts; see {@link #load()}. */
    public String hotkey() {
        return values.getProperty("hotkey");
    }

    public void hotkey(String value) {
        values.setProperty("hotkey",
                ModifierKey.isKnown(value) ? value : defaults.getProperty("hotkey"));
    }

    public String language() {
        return values.getProperty("language");
    }

    public void language(String value) {
        values.setProperty("language",
                value != null && isLanguage(value.strip()) ? value.strip() : defaults.getProperty("language"));
    }

    /**
     * A code such as {@code pl}, {@code pt-BR} or {@code auto}, or a name such as
     * {@code polish}, which whisper.cpp also takes. Not checked against a list, since the
     * models differ in what they know; only that it is the shape of one. It is handed to
     * the native side as it is, where anything else fails every dictation.
     */
    private static boolean isLanguage(String value) {
        return value != null && value.matches("[\\p{L}\\p{N}_-]{1,32}");
    }

    private static String printable(String value) {
        return value == null ? "" : value.replaceAll("\\p{Cntrl}", "").strip();
    }

    /** Null when the text is not a path on this system; a leading {@code ~/} is the home folder. */
    private static Path path(String value) {
        try {
            if (value.startsWith("~/")) {
                return Path.of(System.getProperty("user.home"), value.substring(2));
            }
            return Path.of(value);
        } catch (InvalidPathException e) {
            return null;
        }
    }

    public boolean injectEnabled() {
        return Boolean.parseBoolean(values.getProperty("inject.enabled"));
    }

    public void injectEnabled(boolean value) {
        values.setProperty("inject.enabled", String.valueOf(value));
    }

    /** Clamped: a negative delay made Thread.sleep throw and the clipboard never came back. */
    public int restoreDelayMillis() {
        return Math.clamp(intValue("inject.restoreDelayMillis", 200), 0, MAX_RESTORE_DELAY_MILLIS);
    }

    public void restoreDelayMillis(int value) {
        values.setProperty("inject.restoreDelayMillis", String.valueOf(value));
    }

    public int indicatorBottomMargin() {
        return Math.max(0, intValue("ui.indicatorBottomMargin", 40));
    }

    public void indicatorBottomMargin(int value) {
        values.setProperty("ui.indicatorBottomMargin", String.valueOf(value));
    }

    public boolean historyEnabled() {
        return Boolean.parseBoolean(values.getProperty("history.enabled"));
    }

    public void historyEnabled(boolean value) {
        values.setProperty("history.enabled", String.valueOf(value));
    }

    /**
     * The model whisper.cpp loads. Here and not only in application.yml because the yml is
     * inside the signed bundle: a model chosen from disk keeps its own file name, and this
     * is the only place that name can be remembered. A leading {@code ~/} is expanded, since
     * that is how anyone editing the file by hand writes a path.
     */
    public Path modelPath() {
        // Checked when the file was loaded, so this cannot fail; the fallback is for a
        // default that somehow could.
        Path path = path(values.getProperty("model.path"));
        return path != null ? path : Path.of(defaults.getProperty("model.path"));
    }

    public void modelPath(Path value) {
        values.setProperty("model.path", value.toAbsolutePath().toString());
    }

    /**
     * The catalogue id of the model in use; empty when the user picked a file of their own,
     * in which case {@link #modelPath()} is all there is to know.
     */
    public String modelId() {
        return values.getProperty("model.id");
    }

    public void modelId(String value) {
        values.setProperty("model.id", printable(value));
    }

    /** The input device by name; empty for whatever the system uses by default. */
    public String microphone() {
        return values.getProperty("microphone");
    }

    public void microphone(String value) {
        values.setProperty("microphone", printable(value));
    }

    /** Double-tap the shortcut to keep recording without holding it. */
    public boolean handsFreeEnabled() {
        return Boolean.parseBoolean(values.getProperty("handsfree.enabled"));
    }

    public void handsFreeEnabled(boolean value) {
        values.setProperty("handsfree.enabled", String.valueOf(value));
    }

    /** Drop "um", "uh", "yyy" and the like before the text is delivered. */
    public boolean removeFillers() {
        return Boolean.parseBoolean(values.getProperty("text.removeFillers"));
    }

    public void removeFillers(boolean value) {
        values.setProperty("text.removeFillers", String.valueOf(value));
    }

    /** Days a dictation stays in the history; 0 keeps it until it is deleted by hand. */
    public int historyRetentionDays() {
        return Math.clamp(intValue("history.retentionDays", 0), 0, 3650);
    }

    public void historyRetentionDays(int value) {
        values.setProperty("history.retentionDays", String.valueOf(value));
    }

    public Path file() {
        return file;
    }

    private int intValue(String key, int fallback) {
        try {
            return Integer.parseInt(values.getProperty(key));
        } catch (RuntimeException e) {
            return fallback;
        }
    }
}
