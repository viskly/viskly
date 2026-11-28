// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Container;
import java.awt.Frame;
import java.awt.Graphics2D;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import com.viskly.asr.SpeechEngine;
import com.viskly.audio.MicrophoneCapture;
import com.viskly.audio.MicrophoneConsent;
import com.viskly.audio.PreviewMicrophone;
import com.viskly.config.VisklyProperties;
import com.viskly.history.HistoryStore;
import com.viskly.hotkey.HotkeyListener;
import com.viskly.inject.TextInjector;
import com.viskly.model.ModelStore;
import com.viskly.session.SessionEvents;
import com.viskly.settings.Settings;
import com.viskly.text.Dictionary;
import com.viskly.text.Snippets;
import com.viskly.ui.theme.Sidebar;
import com.viskly.update.UpdateCheck;

/**
 * A developer tool, not a test: shows the settings window without starting Viskly.
 *
 * <p>Looking at the window used to mean running the application, which installs the
 * shortcut monitor, opens the microphone and reads the real {@code ~/.viskly}. On a machine
 * where Viskly is in daily use that records its owner and edits their settings. This main
 * class builds only the window, over a throwaway home directory and with stand-ins for
 * everything that would touch the keyboard, the microphone or the pasteboard.
 *
 * <p>Run it after {@code mvn test-compile}, with the test classes on the class path:
 *
 * <pre>
 * java -cp target/classes:target/test-classes:$(mvn -q dependency:build-classpath \
 *     -Dmdep.outputFile=/dev/stdout) -Dapple.awt.UIElement=true \
 *     --enable-native-access=ALL-UNNAMED com.viskly.ui.SettingsPreview [directory]
 * </pre>
 *
 * <p>With no argument the window stays open to be clicked through. With a directory, every
 * section is rendered to a PNG there, in the states that are awkward to reach by hand
 * (empty lists, a refused entry, each answer macOS can give about the microphone), and the
 * program exits.
 *
 * <p>What is real: {@code Settings}, {@code Dictionary}, {@code Snippets}, {@code
 * HistoryStore} and {@code ModelStore}, all under the temporary home; {@code
 * WhisperCppEngine}, constructed and never loaded, because the window takes the concrete
 * class; {@code UpdateCheck}, which reaches the network only if Check now is pressed. What
 * is fake: the shortcut, the paste, and the inputs behind {@code MicrophoneCapture}.
 */
public final class SettingsPreview {

    private static final String STUDIO = "Studio Condenser USB Microphone with a very long name";

    private SettingsPreview() {
    }

    public static void main(String[] args) throws Exception {
        // First, before any class that looks under user.home is loaded: the stores resolve
        // their files in their constructors, and the real ~/.viskly must not be touched.
        Path home = Files.createTempDirectory("viskly-preview");
        System.setProperty("user.home", home.toString());

        VisklyProperties props = new VisklyProperties(
                home.resolve(".viskly/models/" + ModelStore.FILE), "pl", 0,
                new VisklyProperties.Hotkey("RIGHT_COMMAND"),
                new VisklyProperties.Audio(16_000, 1, 300),
                new VisklyProperties.Inject(true, 40, 200),
                new VisklyProperties.Ui(40),
                new VisklyProperties.Asr(true, 96, false));

        Settings settings = new Settings(props);
        if (!settings.file().startsWith(home)) {
            throw new IllegalStateException("Settings resolved outside the preview home: " + settings.file());
        }
        // A device that is not plugged in, a code the list does not offer and a number of
        // days it does not offer either: the three values the window has to keep.
        settings.microphone(STUDIO);
        settings.language("yue");
        settings.historyRetentionDays(14);

        Dictionary dictionary = new Dictionary();
        Snippets snippets = new Snippets();
        HistoryStore history = new HistoryStore(settings);
        seed(dictionary, snippets, history);

        AtomicReference<MicrophoneConsent> consent = new AtomicReference<>(MicrophoneConsent.AUTHORIZED);
        boolean[] canPaste = {true};
        MicrophoneCapture microphone = PreviewMicrophone.started(settings,
                List.of("MacBook Pro Microphone", "AirPods Pro", "Webcam C920"), true, consent::get);

        ModelStore models = new ModelStore(props, settings);
        SettingsWindow window = new SettingsWindow(settings, models,
                new SpeechEngine(models, props), history, new NoShortcut(),
                new NoPaste(canPaste), new UpdateCheck(), microphone, dictionary, snippets);

        if (args.length == 0) {
            window.show(SettingsWindow.GENERAL);
            return;
        }
        Path shots = Files.createDirectories(Path.of(args[0]));
        capture(window, shots, settings, dictionary, snippets, consent, canPaste);
        System.exit(0);
    }

    private static void seed(Dictionary dictionary, Snippets snippets, HistoryStore history) {
        dictionary.add("", "Viskly");
        dictionary.add("wisely", "Viskly");
        dictionary.add("", "Krawczyk");
        dictionary.add("kubernetes", "Kubernetes");
        dictionary.add("a phrase the model keeps hearing in a way that is much too long to fit",
                "Konstantynopolitańczykowianeczka and a replacement that does not fit on the line either");
        dictionary.add("", "whisper.cpp");
        dictionary.add("post gres", "PostgreSQL");
        dictionary.add("", "Szczebrzeszyn");

        snippets.add("my address", "Karol Example\nul. Długa 12/4\n00-001 Warszawa\nPolska");
        snippets.add("signature", "Best regards,\nKarol");
        snippets.add("today", "Notes from {{date}} at {{time}}");
        snippets.add("standard reply for a request that we cannot take on this quarter",
                "Thank you for getting in touch. We are fully booked until the end of the quarter "
                        + "and cannot take this on, but we would be glad to talk again after that.");

        history.onTranscript(new SessionEvents.TranscriptReady("The first dictation of the preview.", 310, 2400));
        history.onTranscript(new SessionEvents.TranscriptReady(
                "A longer one, to see where the sentence is cut when it does not fit on the card "
                        + "any more and has to end in an ellipsis.", 720, 9100));
    }

    // ---------- screenshots ----------

    private static void capture(SettingsWindow window, Path shots, Settings settings,
                                Dictionary dictionary, Snippets snippets,
                                AtomicReference<MicrophoneConsent> consent, boolean[] canPaste)
            throws Exception {
        show(window, SettingsWindow.MODEL);
        shot(shots, "01-model");

        show(window, SettingsWindow.GENERAL);
        shot(shots, "02-general-top");
        onEdt(() -> scrollTo(1.0));
        shot(shots, "03-general-bottom");
        onEdt(() -> {
            scrollTo(0.0);
            languageSelect().setPopupVisible(true);
        });
        // The list is taller than the window, so Swing puts it in a window of its own and
        // it is not part of the frame's picture.
        paint((Container) languageSelect().getUI().getAccessibleChild(languageSelect(), 0),
                shots, "04-general-language-list");
        onEdt(() -> languageSelect().setPopupVisible(false));
        onEdt(() -> button(frame(), "Save").doClick());
        Properties saved = new Properties();
        try (InputStream in = Files.newInputStream(settings.file())) {
            saved.load(in);
        }
        check("Save keeps a microphone that is not plugged in", STUDIO.equals(saved.getProperty("microphone")));
        check("Save keeps a language code the list does not offer", "yue".equals(saved.getProperty("language")));
        check("Save keeps a number of days the list does not offer",
                "14".equals(saved.getProperty("history.retentionDays")));

        show(window, SettingsWindow.DICTIONARY);
        shot(shots, "05-dictionary");
        int entries = dictionary.entries().size();
        onEdt(() -> {
            List<JTextField> fields = showing(JTextField.class);
            fields.get(0).setText("wisely");
            fields.get(0).postActionEvent();
        });
        shot(shots, "06-dictionary-refused");
        check("A refused entry changes nothing", dictionary.entries().size() == entries);
        onEdt(() -> {
            List<JTextField> fields = showing(JTextField.class);
            fields.get(0).setText("fabel");
            fields.get(1).setText("Fable");
            fields.get(1).postActionEvent();
        });
        shot(shots, "07-dictionary-added");
        check("Return adds the entry", dictionary.entries().size() == entries + 1
                && dictionary.entries().getLast().equals(new Dictionary.Entry("fabel", "Fable")));
        onEdt(() -> button(frame(), "Remove").doClick());
        check("The cross removes the newest entry", dictionary.entries().size() == entries
                && !dictionary.entries().contains(new Dictionary.Entry("fabel", "Fable")));
        onEdt(() -> scrollTo(1.0));
        shot(shots, "08-dictionary-bottom");
        dictionary.entries().forEach(dictionary::remove);
        show(window, SettingsWindow.DICTIONARY);
        shot(shots, "09-dictionary-empty");

        show(window, SettingsWindow.SNIPPETS);
        shot(shots, "10-snippets");
        int count = snippets.all().size();
        onEdt(() -> {
            showing(JTextField.class).getFirst().setText("thanks");
            showing(JTextArea.class).getFirst().setText("Thank you,\nKarol");
            button(frame(), "Add").doClick();
        });
        shot(shots, "11-snippets-added");
        check("Add saves the snippet with its line break", snippets.all().size() == count + 1
                && snippets.all().getLast().equals(new Snippets.Snippet("thanks", "Thank you,\nKarol")));
        // Removing a snippet asks first, in a modal dialog: the click must not be waited
        // for, or this thread would wait for an answer only it can give.
        SwingUtilities.invokeLater(() -> button(frame(), "Remove").doClick());
        settle();
        Window dialog = dialog();
        paint(((JDialog) dialog).getContentPane(), shots, "12-snippets-remove-asks");
        check("Nothing is removed before the answer", snippets.all().size() == count + 1);
        onEdt(() -> button(dialog, "Remove").doClick());
        check("Confirming removes the snippet", snippets.all().size() == count);
        onEdt(() -> scrollTo(1.0));
        shot(shots, "13-snippets-bottom");
        snippets.all().forEach(snippets::remove);
        show(window, SettingsWindow.SNIPPETS);
        onEdt(() -> scrollTo(0.0));
        shot(shots, "14-snippets-empty");

        show(window, SettingsWindow.HISTORY);
        shot(shots, "15-history");

        for (MicrophoneConsent answer : MicrophoneConsent.values()) {
            consent.set(answer);
            show(window, SettingsWindow.PERMISSIONS);
            shot(shots, "16-permissions-" + answer.name().toLowerCase());
        }
        consent.set(MicrophoneConsent.DENIED);
        canPaste[0] = false;
        show(window, SettingsWindow.PERMISSIONS);
        shot(shots, "17-permissions-nothing-granted");
        consent.set(MicrophoneConsent.AUTHORIZED);
        canPaste[0] = true;

        // The smallest the window goes, where anything that only just fitted stops fitting.
        onEdt(() -> frame().setSize(frame().getMinimumSize()));
        for (int section : new int[] {SettingsWindow.GENERAL, SettingsWindow.SNIPPETS,
                SettingsWindow.PERMISSIONS}) {
            show(window, section);
            shot(shots, "18-smallest-section-" + section);
        }
        System.out.println("Preview home: " + settings.file().getParent());
    }

    /**
     * Only the first section goes through the window's own show(), which brings the window
     * to the front. After that the sidebar is asked directly, as a click would: taking the
     * focus twenty times over would be twenty interruptions for whoever is at the keyboard.
     */
    private static void show(SettingsWindow window, int section) throws Exception {
        if (Frame.getFrames().length == 0) {
            window.show(section);
            settle();
            return;
        }
        onEdt(() -> showing(Sidebar.class).getFirst().select(section));
    }

    /** Long enough for the work the panes do off the event thread to have come back. */
    private static void settle() throws Exception {
        for (int i = 0; i < 3; i++) {
            Thread.sleep(250);
            SwingUtilities.invokeAndWait(() -> { });
        }
    }

    private static void onEdt(Runnable action) throws Exception {
        SwingUtilities.invokeAndWait(action);
        settle();
    }

    /**
     * Painted, not grabbed from the screen: no screen-recording consent, and the result is
     * the same wherever the window happens to be. The layered pane rather than the content
     * pane, so an open dropdown is in the picture. Twice the size, as on a Retina display.
     */
    private static void shot(Path directory, String name) throws Exception {
        paint(null, directory, name);
    }

    /** @param what the component to paint, or null for the whole window */
    private static void paint(Container what, Path directory, String name) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            Container all = what != null ? what : frame().getLayeredPane();
            BufferedImage image = new BufferedImage(all.getWidth() * 2, all.getHeight() * 2,
                    BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            g.scale(2, 2);
            all.paint(g);
            g.dispose();
            try {
                ImageIO.write(image, "png", directory.resolve(name + ".png").toFile());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** The first button in view with this label; the crosses of a list answer to "Remove". */
    private static AbstractButton button(Container within, String label) {
        List<AbstractButton> found = new ArrayList<>();
        collect(within, AbstractButton.class, found);
        for (AbstractButton button : found) {
            if (label.equals(button.getText())
                    || label.equals(button.getAccessibleContext().getAccessibleName())) {
                return button;
            }
        }
        throw new IllegalStateException("No button \"" + label + "\" in view");
    }

    private static Window dialog() {
        for (Window window : Window.getWindows()) {
            if (window instanceof JDialog && window.isShowing()) {
                return window;
            }
        }
        throw new IllegalStateException("No dialog is open");
    }

    /** Loud and fatal: a preview that goes on after a failed check shows a wrong picture. */
    private static void check(String what, boolean holds) {
        if (!holds) {
            throw new IllegalStateException("Check failed: " + what);
        }
        System.out.println("ok: " + what);
    }

    private static JFrame frame() {
        for (Frame frame : Frame.getFrames()) {
            if (frame instanceof JFrame swing && "Viskly".equals(frame.getTitle())) {
                return swing;
            }
        }
        throw new IllegalStateException("The settings window has not been built");
    }

    /** @param fraction 0 for the top of the section in view, 1 for its end */
    private static void scrollTo(double fraction) {
        for (JScrollPane scroller : showing(JScrollPane.class)) {
            var bar = scroller.getVerticalScrollBar();
            bar.setValue((int) ((bar.getMaximum() - bar.getVisibleAmount()) * fraction));
        }
    }

    private static JComboBox<?> languageSelect() {
        for (JComboBox<?> box : showing(JComboBox.class)) {
            if (box.getSelectedItem() instanceof Languages.Language) {
                return box;
            }
        }
        throw new IllegalStateException("No language list in view");
    }

    private static <T> List<T> showing(Class<T> type) {
        List<T> found = new ArrayList<>();
        collect(frame().getContentPane(), type, found);
        return found;
    }

    private static <T> void collect(Container parent, Class<T> type, List<T> into) {
        for (java.awt.Component child : parent.getComponents()) {
            if (type.isInstance(child) && child.isShowing()) {
                into.add(type.cast(child));
            }
            if (child instanceof Container container) {
                collect(container, type, into);
            }
        }
    }

    // ---------- stand-ins ----------

    /** Installs nothing and never fires: the preview must not see a single key. */
    private static final class NoShortcut implements HotkeyListener {

        @Override
        public void listen(Callbacks callbacks) {
        }

        @Override
        public void setKey(String name) {
        }

        @Override
        public boolean isActive() {
            return true;
        }

        @Override
        public void close() {
        }
    }

    /** Touches neither the pasteboard nor the Accessibility prompt. */
    private record NoPaste(boolean[] allowed) implements TextInjector {

        @Override
        public Result insert(String text) {
            return Result.FAILED;
        }

        @Override
        public Result copy(String text) {
            return Result.FAILED;
        }

        @Override
        public boolean canPaste() {
            return allowed[0];
        }
    }
}
