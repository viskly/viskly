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

import com.viskly.audio.MicrophoneCapture;
import com.viskly.audio.MicrophoneConsent;
import com.viskly.audio.PreviewMicrophone;
import com.viskly.config.VisklyProperties;
import com.viskly.history.HistoryStore;
import com.viskly.hotkey.HotkeyListener;
import com.viskly.inject.TextInjector;
import com.viskly.model.ModelCatalog;
import com.viskly.model.ModelSpec;
import com.viskly.model.ModelStore;
import com.viskly.session.SessionEvents;
import com.viskly.settings.Settings;
import com.viskly.text.Dictionary;
import com.viskly.text.Snippets;
import com.viskly.ui.theme.Ask;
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
 * (empty lists, a refused entry, each answer macOS can give about the microphone, a
 * download on a connection that drops, stalls and is refused), and the program exits.
 *
 * <p>What is real: {@code Settings}, {@code Dictionary}, {@code Snippets} and {@code
 * HistoryStore}, all under the temporary home; {@code ModelStore} and {@code SpeechEngine}
 * too, but over {@link FakeModels}: the real catalogue with every address pointing at a
 * server on this machine, and a loader that loads nothing, so Download in the preview
 * fetches zeros from localhost and never a model from the network; {@code UpdateCheck},
 * which reaches the network only if Check now is pressed. What is fake: the shortcut, the
 * paste, and the inputs behind {@code MicrophoneCapture}.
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

        // Clicked through by hand, every download has to be able to finish, so every file
        // gets its checksum worked out: a few seconds at startup. The screenshots need
        // only the small models to finish.
        FakeModels models = new FakeModels(home.resolve(".viskly/models"), settings,
                ModelCatalog.all(), args.length == 0 ? Long.MAX_VALUE : FakeModels.HASHED_UP_TO);
        if (args.length == 0) {
            // Slow enough to watch, and to press Cancel on.
            for (ModelSpec spec : models.store.catalogue()) {
                models.line(spec.id()).fast = 0;
                models.line(spec.id()).trickle = 12_000_000;
            }
            models.loadMillis = 2_000;
            window(settings, models, new ModelActivity(models.store, models.engine), history,
                    canPaste, microphone, dictionary, snippets).show(SettingsWindow.MODEL);
            return;
        }

        // One retry, eight seconds after the connection dropped: long enough to be in the
        // picture, short enough to wait for.
        ModelActivity activity = new ModelActivity(models.store, models.engine, new long[] {8_000},
                1_000, System::nanoTime);
        SettingsWindow window = window(settings, models, activity, history, canPaste, microphone,
                dictionary, snippets);
        Path shots = Files.createDirectories(Path.of(args[0]));
        models(window, shots, home, models, activity);
        capture(window, shots, settings, dictionary, snippets, consent, canPaste);
        models.close();
        // Half a gigabyte of zeros by now, which nobody will look at again.
        for (Path folder : List.of(models.directory, home.resolve("Downloads"))) {
            try (var files = Files.walk(folder)) {
                files.sorted(java.util.Comparator.reverseOrder()).forEach(file -> file.toFile().delete());
            }
        }
        System.exit(0);
    }

    private static SettingsWindow window(Settings settings, FakeModels models, ModelActivity activity,
                                         HistoryStore history, boolean[] canPaste,
                                         MicrophoneCapture microphone, Dictionary dictionary,
                                         Snippets snippets) {
        return new SettingsWindow(settings, models.store, models.engine, activity, history,
                new NoShortcut(), new NoPaste(canPaste), new UpdateCheck(), microphone,
                dictionary, snippets);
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
        show(window, SettingsWindow.GENERAL);
        shot(shots, "02-general-top");
        onEdt(() -> scrollTo(1.0));
        shot(shots, "03-general-bottom");

        // The answer to Check now when a release is out, without asking GitHub.
        SwingUtilities.invokeLater(() -> Ask.confirm(frame(), "Version 0.4.0 is out",
                GeneralPane.updateAdvice("0.3.0"), "Open the download page", false));
        settle();
        Window update = dialog();
        paint(((JDialog) update).getContentPane(), shots, "03b-general-update-asks");
        onEdt(() -> button(update, "Cancel").doClick());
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

    // ---------- the Models section ----------

    private static final String TURBO = "Whisper large-v3-turbo";
    private static final String LARGE = "Whisper large-v3";
    private static final String SMALL = "Whisper small";
    private static final String BASE = "Whisper base";
    private static final String PARAKEET = "Parakeet TDT 0.6B v3";
    private static final String MOONSHINE = "Moonshine base";

    /**
     * Walks the Models section through what a person meets there, in the order they would:
     * a fresh install, a first download on a connection that drops, stalls and comes back,
     * a second and third model, switching, a model that will not load, deleting, a file of
     * their own, a server that refuses. Every picture is taken from the running window,
     * with the real store and engine underneath, so what it shows is what the code does.
     */
    private static void models(SettingsWindow window, Path shots, Path home, FakeModels models,
                               ModelActivity activity) throws Exception {
        show(window, SettingsWindow.MODEL);
        shot(shots, "m01-fresh-install");
        onEdt(() -> frame().setSize(frame().getMinimumSize()));
        shot(shots, "m02-fresh-install-smallest");
        onEdt(() -> frame().setSize(880, 640));

        // The connection dies at 241 MB; the next attempt is announced, made, and dies at
        // once; what is left is an interrupted download that Resume continues.
        FakeModels.Line line = models.line(id(models, TURBO));
        line.cutAfter = 241_000_000L;
        press(TURBO, "Download");
        await(models, activity, TURBO, ModelRows.State.RECONNECTING);
        shot(shots, "m03-connection-lost-trying-again");
        line.cutAfter = 0;
        await(models, activity, TURBO, ModelRows.State.INTERRUPTED);
        shot(shots, "m04-interrupted-resumable");

        line.cutAfter = -1;
        line.fast = 0;
        line.trickle = 3_300_000;
        press(TURBO, "Resume");
        await(models, activity, TURBO, ModelRows.State.DOWNLOADING);
        Thread.sleep(7_000); // for the speed to have settled
        shot(shots, "m05-downloading");
        check("The other downloads wait", button(card(BASE), "Download") != null
                && !button(card(BASE), "Download").isEnabled());

        line.trickle = 0;
        Thread.sleep(9_000);
        shot(shots, "m06-downloading-no-data");
        press(TURBO, "Cancel");
        shot(shots, "m07-stopping");
        line.trickle = 3_300_000; // the store sees a cancel at its next read
        await(models, activity, TURBO, ModelRows.State.PAUSED);
        shot(shots, "m08-paused");

        // A download that finishes while nothing is in use is loaded at once.
        models.loadMillis = 2_500;
        press(BASE, "Download");
        await(models, activity, BASE, ModelRows.State.LOADING);
        shot(shots, "m09-downloaded-loading");
        await(models, activity, BASE, ModelRows.State.ACTIVE);
        shot(shots, "m10-first-model-active");

        // With one in use, another that arrives is only installed.
        models.seed(id(models, SMALL));
        models.seed(id(models, LARGE));
        press(MOONSHINE, "Download");
        await(models, activity, MOONSHINE, ModelRows.State.INSTALLED);
        check("A download beside a working model does not replace it",
                models.engine.activeModel().orElseThrow().name().equals(BASE));
        shot(shots, "m11-several-installed");

        press(SMALL, "Use");
        await(models, activity, SMALL, ModelRows.State.LOADING);
        shot(shots, "m12-switching");
        await(models, activity, SMALL, ModelRows.State.ACTIVE);
        shot(shots, "m13-switched");

        models.loadMillis = 300;
        models.broken.put(LARGE, "whisper.cpp could not load ggml-large-v3-q5_0.bin: the file is "
                + "incomplete, damaged or not a whisper.cpp model (not all tensors loaded).");
        press(LARGE, "Use");
        await(models, activity, LARGE, ModelRows.State.LOAD_FAILED);
        check("A failed switch leaves the previous model in use",
                models.engine.activeModel().orElseThrow().name().equals(SMALL));
        shot(shots, "m14-would-not-load");

        // Deleting asks first, in a modal dialog: the click must not be waited for.
        SwingUtilities.invokeLater(() -> button(card(MOONSHINE), "Delete").doClick());
        settle();
        Window dialog = dialog();
        paint(((JDialog) dialog).getContentPane(), shots, "m15-delete-asks");
        check("Nothing is deleted before the answer", models.store.isInstalled(id(models, MOONSHINE)));
        onEdt(() -> button(dialog, "Delete").doClick());
        check("Confirming deletes the model", !models.store.isInstalled(id(models, MOONSHINE)));

        // Files of the user's own: one with a name that fits nowhere, one that will not load.
        String longName = "ggml-large-v3-turbo-polish-finetune-2026-09-experimental-q8_0.bin";
        activity.install(FakeModels.ggml(home.resolve("Downloads/" + longName), 85_000_000));
        await("the file to be in use", () -> !activity.installing());
        check("A chosen file is put to use",
                models.engine.activeModel().orElseThrow().name().equals(longName));
        shot(shots, "m16-own-file-in-use");
        models.broken.put("ggml-medium-q5_0.bin", "whisper.cpp could not load ggml-medium-q5_0.bin: "
                + "the file is incomplete, damaged or not a whisper.cpp model.");
        activity.install(FakeModels.ggml(home.resolve("Downloads/ggml-medium-q5_0.bin"), 20_000_000));
        await("the file to be refused", () -> !activity.installing());
        check("A chosen file that will not load is removed again",
                !Files.exists(models.directory.resolve("ggml-medium-q5_0.bin")));
        shot(shots, "m17-own-file-refused");

        models.line(id(models, PARAKEET)).status = 503;
        press(PARAKEET, "Download");
        await(models, activity, PARAKEET, ModelRows.State.FAILED);
        onEdt(() -> scrollTo(1.0));
        shot(shots, "m18-server-refused");

        // The smallest the window goes, with a download running and every kind of card.
        line.trickle = 800_000;
        press(TURBO, "Resume");
        await(models, activity, TURBO, ModelRows.State.DOWNLOADING);
        onEdt(() -> {
            frame().setSize(frame().getMinimumSize());
            scrollTo(0.0);
        });
        Thread.sleep(4_000);
        shot(shots, "m19-smallest-top");
        onEdt(() -> scrollTo(0.5));
        shot(shots, "m20-smallest-middle");
        onEdt(() -> scrollTo(1.0));
        shot(shots, "m21-smallest-bottom");

        // Closed and opened again: the download went on, and the card knows where it is.
        long before = activity.transfer().orElseThrow().received();
        onEdt(() -> frame().setVisible(false));
        Thread.sleep(3_000);
        window.show(SettingsWindow.MODEL);
        settle();
        check("The download went on behind the closed window",
                activity.transfer().orElseThrow().received() > before);
        check("and the card shows it", card(TURBO).row().state() == ModelRows.State.DOWNLOADING
                && card(TURBO).row().onDisk() > before);
        onEdt(() -> frame().setSize(880, 640));
        onEdt(() -> card(TURBO).scrollRectToVisible(
                new java.awt.Rectangle(0, -12, 10, card(TURBO).getHeight() + 24)));
        shot(shots, "m22-reopened-still-downloading");
        press(TURBO, "Cancel");
        await(models, activity, TURBO, ModelRows.State.PAUSED);
    }

    private static String id(FakeModels models, String name) {
        return models.store.catalogue().stream().filter(spec -> spec.name().equals(name))
                .findFirst().orElseThrow().id();
    }

    private static ModelCard card(String name) {
        for (ModelCard card : showing(ModelCard.class)) {
            if (card.row().name().equals(name)) {
                return card;
            }
        }
        throw new IllegalStateException("No card for " + name);
    }

    private static void press(String model, String label) throws Exception {
        onEdt(() -> button(card(model), label).doClick());
    }

    private static void await(FakeModels models, ModelActivity activity, String name,
                              ModelRows.State state) throws Exception {
        String id = id(models, name);
        await(name + " to be " + state, () -> ModelRows.rows(models.store, models.engine, activity)
                .stream().anyMatch(row -> row.key().equals(id) && row.state() == state));
    }

    private static void await(String what, java.util.function.BooleanSupplier condition)
            throws Exception {
        long deadline = System.nanoTime() + 90_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("Timed out waiting for " + what);
            }
            Thread.sleep(50);
        }
        settle();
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
