// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Supplier;

import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.viskly.audio.MicrophoneCapture;
import com.viskly.audio.MicrophoneStatus;
import com.viskly.hotkey.ModifierKey;
import com.viskly.settings.Settings;
import com.viskly.ui.theme.Ask;
import com.viskly.ui.theme.Column;
import com.viskly.ui.theme.Field;
import com.viskly.ui.theme.FlatButton;
import com.viskly.ui.theme.Group;
import com.viskly.ui.theme.Hint;
import com.viskly.ui.theme.Icons;
import com.viskly.ui.theme.Ink;
import com.viskly.ui.theme.Pane;
import com.viskly.ui.theme.Row;
import com.viskly.ui.theme.Scroll;
import com.viskly.ui.theme.Select;
import com.viskly.ui.theme.Toggle;
import com.viskly.update.UpdateCheck;

/**
 * The General section: everything in {@code config.properties} that has a control.
 *
 * <p>The rows are grouped by what they are about and the groups scroll, with Save staying
 * put underneath. A dozen settings no longer fit the window, and a Save button that has to
 * be scrolled to is one that people forget to press.
 *
 * <p>Nothing here is applied until Save. The lists that can hold a value the window does
 * not offer (a language code, a microphone that is not plugged in, a number of days typed
 * into the file) keep that value as an entry of its own, so saving something else never
 * replaces it by accident.
 */
final class GeneralPane {

    private static final Logger log = LoggerFactory.getLogger(GeneralPane.class);

    /** Where application.yml sends the log. */
    private static final Path LOG = Path.of(System.getProperty("user.home"), ".viskly", "viskly.log");

    private static final String SAVE_NOTE = "The shortcut applies at once, the rest from the next dictation.";

    private final Settings settings;
    private final MicrophoneCapture microphone;
    private final UpdateCheck updates;
    private final Runnable afterSave;
    private final Supplier<String> diagnostics;

    private final Pane pane = new Pane("Preferences", "General", Ink.AMBER);

    private Select<ModifierKey> keySelect;
    private Toggle handsFreeToggle;
    private Select<String> microphoneSelect;
    private final Hint microphoneInUse = new Hint("Looking for inputs.");
    private Select<Languages.Language> languageSelect;
    private Toggle pasteToggle;
    private Field restoreField;
    private Toggle fillersToggle;
    private Toggle historyToggle;
    private Select<Integer> retentionSelect;
    private Field marginField;

    private final JLabel saveNote = Parts.note(SAVE_NOTE);
    private final Timer saved = new Timer(1800, e -> saveNote.setText(SAVE_NOTE));

    /** The inputs plugged in when they were last listed; null until the first answer. */
    private List<String> present;

    /**
     * @param afterSave   run on the event thread once the settings are written, for the
     *                    parts of the window that show them
     * @param diagnostics the text for Copy diagnostics; called off the event thread, since
     *                    it asks macOS about the microphone and the paste
     */
    GeneralPane(Settings settings, MicrophoneCapture microphone, UpdateCheck updates,
                Runnable afterSave, Supplier<String> diagnostics) {
        this.settings = settings;
        this.microphone = microphone;
        this.updates = updates;
        this.afterSave = afterSave;
        this.diagnostics = diagnostics;
        saved.setRepeats(false);

        Column column = new Column();
        column.row(speaking(), 0);
        column.row(text(), 22);
        column.row(history(), 22);
        column.row(application(), 22);
        column.row(Box.createVerticalStrut(4), 0);
        column.row(Box.createVerticalGlue(), 0);
        pane.row(Scroll.of(column), 0);

        FlatButton save = new FlatButton("Save", FlatButton.Kind.PRIMARY, e -> save());
        JPanel footer = Parts.buttons(save);
        footer.add(Box.createHorizontalStrut(16));
        footer.add(saveNote);
        pane.row(footer, 20);
    }

    JComponent view() {
        return pane;
    }

    /** Called when the section comes into view. */
    void shown() {
        listMicrophones(0);
    }

    // ---------- groups ----------

    private Group speaking() {
        keySelect = new Select<>(ModifierKey.values(),
                ModifierKey.valueOf(settings.hotkey()), ModifierKey::label,
                key -> Icons.keyCap(key.symbol()));

        handsFreeToggle = new Toggle(settings.handsFreeEnabled());

        String chosen = settings.microphone();
        // Just the default and what is stored for now. Listing the devices takes a few
        // hundred milliseconds the first time, so the rest arrives when it is known.
        microphoneSelect = new Select<>(
                Microphones.options(List.of(), chosen).toArray(String[]::new), chosen,
                name -> Microphones.label(name, present)).wide(240);

        List<Languages.Language> languages = Languages.options(settings.language());
        languageSelect = new Select<>(languages.toArray(Languages.Language[]::new),
                Languages.of(settings.language()), Languages.Language::label);

        return new Group("Speaking")
                .row(new Row("Shortcut", "Hold it and speak. Modifiers only, so it types nothing.",
                        keySelect))
                .row(new Row("Hands-free", "Double-tap the shortcut to keep recording.",
                        handsFreeToggle))
                .note("Tap the shortcut twice and let go: the recording keeps running with no "
                        + "key held. Press the shortcut once more to finish, or Escape to throw "
                        + "it away.")
                .row(new Row("Microphone", "The input to listen on.", microphoneSelect))
                // A paragraph and not the row's own line: that one is cut with an ellipsis
                // in a narrow window, and "not connected" is the part that would go.
                .note(microphoneInUse)
                .row(new Row("Language", "What you dictate in.", languageSelect))
                .note("Auto-detect costs a little time on every dictation with Whisper models. "
                        + "Some models detect the language by themselves and ignore this.");
    }

    private Group text() {
        pasteToggle = new Toggle(settings.injectEnabled());
        restoreField = new Field(String.valueOf(settings.restoreDelayMillis()), 120);
        fillersToggle = new Toggle(settings.removeFillers());
        return new Group("Text")
                .row(new Row("Paste into the frontmost app",
                        "Off: the text only reaches the clipboard.", pasteToggle))
                .row(new Row("Clipboard restore",
                        "Milliseconds before your own clipboard comes back.", restoreField))
                .row(new Row("Clean up hesitations",
                        "Remove um, uh, yyy and the like.", fillersToggle));
    }

    private Group history() {
        historyToggle = new Toggle(settings.historyEnabled());
        int days = settings.historyRetentionDays();
        retentionSelect = new Select<>(Retention.options(days).toArray(Integer[]::new), days,
                Retention::label);
        return new Group("History")
                .row(new Row("Keep a history of dictations",
                        "Stored on this machine only, in ~/.viskly/history.db.", historyToggle))
                .row(new Row("Keep them for", "How long a dictation stays in the history.",
                        retentionSelect));
    }

    private Group application() {
        marginField = new Field(String.valueOf(settings.indicatorBottomMargin()), 120);
        FlatButton check = new FlatButton("Check now", FlatButton.Kind.GHOST, null);
        check.addActionListener(e -> checkForUpdates(check));
        FlatButton copy = new FlatButton("Copy diagnostics", FlatButton.Kind.GHOST, null);
        copy.addActionListener(e -> copyDiagnostics(copy));
        return new Group("Application")
                .row(new Row("Indicator height",
                        "Pixels between the pill and the top edge of the Dock.", marginField))
                .row(new Row("Updates",
                        "Asks GitHub for the latest release. Only when you press this.", check))
                .row(new Row("Log", "What Viskly did, and what went wrong.",
                        new FlatButton("Show the log", FlatButton.Kind.GHOST, e -> Parts.reveal(LOG))))
                .row(new Row("Diagnostics", "Versions and state for a bug report.", copy))
                .note("Copy diagnostics puts on the clipboard the versions of Viskly, macOS and "
                        + "Java, the model in use, the language, the shortcut, and whether the "
                        + "microphone and the paste work. Nothing you dictated, nothing from the "
                        + "dictionary or the snippets, and no device names; your home folder "
                        + "appears only as a tilde.");
    }

    /**
     * Gathered on a thread of its own: it asks macOS about the microphone and Accessibility,
     * a few milliseconds each on a good day.
     */
    private void copyDiagnostics(FlatButton button) {
        button.setEnabled(false);
        Thread.ofVirtual().name("viskly-diagnostics").start(() -> {
            String text;
            try {
                text = diagnostics.get();
            } catch (RuntimeException e) {
                log.warn("Could not gather the diagnostics", e);
                text = null;
            }
            String gathered = text;
            SwingUtilities.invokeLater(() -> {
                if (gathered != null) {
                    Toolkit.getDefaultToolkit().getSystemClipboard()
                            .setContents(new StringSelection(gathered), null);
                }
                // On the button itself, where the eye already is; it goes back by itself.
                button.setText(gathered != null ? "Copied" : "Could not copy");
                button.setEnabled(true);
                Timer back = new Timer(1800, e -> button.setText("Copy diagnostics"));
                back.setRepeats(false);
                back.start();
            });
        });
    }

    // ---------- microphone ----------

    /**
     * Fills the picker and the line under its name, from a thread of its own: listing the
     * devices walks every audio device on the machine, and reading the status asks macOS.
     *
     * @param delayMillis how long to wait first. After a save the capture reopens its line
     *                    in the background, and asking at once would report the old one.
     */
    private void listMicrophones(int delayMillis) {
        Thread.ofVirtual().name("viskly-settings-microphones").start(() -> {
            try {
                if (delayMillis > 0) {
                    Thread.sleep(delayMillis);
                }
                List<String> devices = microphone.devices();
                MicrophoneStatus status = microphone.status();
                SwingUtilities.invokeLater(() -> showMicrophones(devices, status));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException e) {
                log.warn("Could not list the microphones", e);
                SwingUtilities.invokeLater(() ->
                        microphoneInUse.text("Could not list the inputs. The reason is in the log."));
            }
        });
    }

    private void showMicrophones(List<String> devices, MicrophoneStatus status) {
        // What the user has picked and not saved yet stays picked, and both it and the
        // saved choice stay in the list whether or not they are plugged in.
        String picked = microphoneSelect.chosen();
        present = devices;
        microphoneSelect.items(Microphones.options(devices, settings.microphone(), picked), picked);
        microphoneInUse.text(Microphones.inUse(status));
    }

    // ---------- updates ----------

    private void checkForUpdates(FlatButton button) {
        button.setEnabled(false);
        button.setText("Checking");
        Thread.ofVirtual().name("viskly-update-check").start(() -> {
            UpdateCheck.Result result = updates.check();
            SwingUtilities.invokeLater(() -> {
                button.setText("Check now");
                button.setEnabled(true);
                showUpdate(result);
            });
        });
    }

    private void showUpdate(UpdateCheck.Result result) {
        java.awt.Window owner = SwingUtilities.getWindowAncestor(pane);
        switch (result) {
            case UpdateCheck.Result.UpToDate up -> Ask.tell(owner, "Up to date",
                    "Version " + up.installed() + " is the latest one.");
            case UpdateCheck.Result.Failed failed -> Ask.tell(owner, "Could not check",
                    failed.reason());
            case UpdateCheck.Result.Available available -> {
                // Said before the download, because people expect to start over. The model,
                // settings and history live outside the app, so they stay whatever happens.
                // The consents stay only between two builds signed by the same Developer
                // ID, which is every release; macOS knows a build somebody made themselves
                // by the hash of its ad-hoc signature, and replacing that one with anything
                // loses Accessibility. Both are said, since the window cannot tell which
                // it is running as. Quitting comes first because Finder will not replace an
                // application that is running.
                boolean open = Ask.confirm(owner, "Version " + available.latest() + " is out",
                        updateAdvice(available.installed()), "Open the download page", false);
                if (open) {
                    Parts.open(available.page());
                }
            }
        }
    }

    /** What to do with the download, and what survives it. Apart for the preview to show. */
    static String updateAdvice(String installed) {
        return "You have " + installed + ". The download page opens in your browser. Quit "
                + "Viskly, then drag the new one over this one in Applications. The models, "
                + "your settings and the history stay. So do the permissions when this copy "
                + "came from the release page; a copy you built yourself has to be given "
                + "Accessibility again.";
    }

    // ---------- save ----------

    private void save() {
        settings.hotkey(keySelect.chosen().name());
        settings.handsFreeEnabled(handsFreeToggle.isSelected());
        settings.microphone(microphoneSelect.chosen());
        settings.language(languageSelect.chosen().code());
        settings.injectEnabled(pasteToggle.isSelected());
        settings.restoreDelayMillis(number(restoreField.getText(), settings.restoreDelayMillis()));
        settings.removeFillers(fillersToggle.isSelected());
        settings.historyEnabled(historyToggle.isSelected());
        settings.historyRetentionDays(retentionSelect.chosen());
        settings.indicatorBottomMargin(
                number(marginField.getText(), settings.indicatorBottomMargin()));
        settings.save();

        // A typo in a number keeps the old value, and a value out of range is clamped; the
        // fields show what was actually stored, not what was typed.
        restoreField.setText(String.valueOf(settings.restoreDelayMillis()));
        marginField.setText(String.valueOf(settings.indicatorBottomMargin()));
        saveNote.setText("Saved.");
        saved.restart();
        listMicrophones(400);
        afterSave.run();
    }

    /** A typo in a numeric field keeps the old value instead of throwing away the save. */
    private static int number(String text, int fallback) {
        try {
            return Integer.parseInt(text.strip());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
