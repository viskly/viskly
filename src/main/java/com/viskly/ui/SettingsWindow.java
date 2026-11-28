// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.HeadlessException;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.Box;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.viskly.asr.SpeechEngine;
import com.viskly.audio.MicrophoneCapture;
import com.viskly.audio.MicrophoneConsent;
import com.viskly.audio.MicrophoneStatus;
import com.viskly.history.Dictation;
import com.viskly.history.HistoryStore;
import com.viskly.hotkey.HotkeyListener;
import com.viskly.hotkey.ModifierKey;
import com.viskly.inject.TextInjector;
import com.viskly.model.ModelStore;
import com.viskly.session.SessionEvents;
import com.viskly.settings.Settings;
import com.viskly.text.Dictionary;
import com.viskly.text.Snippets;
import com.viskly.ui.theme.Ask;
import com.viskly.ui.theme.Hint;
import com.viskly.ui.theme.FlatButton;
import com.viskly.ui.theme.Ink;
import com.viskly.ui.theme.Pane;
import com.viskly.ui.theme.Scroll;
import com.viskly.ui.theme.Sidebar;
import com.viskly.update.UpdateCheck;

/**
 * The one window this application has.
 *
 * <p>It exists for what a menu bar icon cannot do: download a model with something to look
 * at, choose between several, change a setting that used to live inside the jar, keep the user's own words and
 * snippets, show what has been dictated, and say which of the macOS consents is missing.
 *
 * <p>Everything in it is painted by this codebase. That is not decoration for its own
 * sake — a {@code JTabbedPane} with default buttons and a {@code JTable} is recognisably a
 * Java application from fifteen years ago, and for a tool that sits in the menu bar all
 * day, looking untrustworthy is a functional problem.
 *
 * <p>Built lazily on first use. Most sessions never open it, and a window nobody asks for
 * has no business costing startup time.
 *
 * <p>The frame, the History and Permissions sections are here. Models, General, Dictionary
 * and Snippets are classes of their own ({@link ModelsPane}, {@link GeneralPane},
 * {@link DictionaryPane}, {@link SnippetsPane}): with them inside, this file was on its way
 * past a thousand lines.
 */
@Component
public class SettingsWindow implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SettingsWindow.class);

    // The position in the sidebar, which is also what show(int) takes. Package-private for
    // the preview harness under src/test, which walks through them.
    static final int MODEL = 0;
    static final int GENERAL = 1;
    static final int DICTIONARY = 2;
    static final int SNIPPETS = 3;
    static final int HISTORY = 4;
    static final int PERMISSIONS = 5;

    /** How often the consents are read again while the Permissions section is in view. */
    private static final int PERMISSIONS_POLL_MILLIS = 2000;

    private final Settings settings;
    private final ModelStore models;
    private final SpeechEngine engine;
    /**
     * Downloads and loads under way. Created with the window bean, long before any frame:
     * a download outlasts the frame being closed, and what the Models section shows when
     * it is opened again has to come from here and not from a widget.
     */
    private final ModelActivity activity;
    /**
     * What the Models section and the foot of the sidebar show. Worked out off the event
     * thread, because it is read from the disk: a listing of the models folder and the
     * size of every file in it, up to five times a second while a download reports.
     */
    private final Latest<Models> modelsView = new Latest<>("viskly-settings-models",
            this::readModels, this::showModels);
    private final HistoryStore history;
    private final HotkeyListener hotkey;
    private final TextInjector injector;
    private final UpdateCheck updates;
    private final MicrophoneCapture microphone;
    private final Dictionary dictionary;
    private final Snippets snippets;

    /** Set last by a build that got to its end; see {@link #open}. Event thread only. */
    private JFrame frame;
    /** The frame is on screen. Written on the event thread, read by whoever has news. */
    private volatile boolean showing;
    private Sidebar sidebar;
    private CardLayout cards;
    private JPanel deck;

    private ModelsPane modelsPane;

    private GeneralPane generalPane;
    private DictionaryPane dictionaryPane;
    private SnippetsPane snippetsPane;

    private Pane historyPane;
    private HistoryList historyList;

    private Pane permissionsPane;
    private PermissionCard microphoneCard;
    private PermissionCard accessibilityCard;
    private Timer permissionsPoll;
    private int section = MODEL;
    /** How the startup load ended has been looked at; it is looked at once. */
    private final AtomicBoolean startupJudged = new AtomicBoolean();
    /**
     * A press that found no model has brought the window forward, and no other press will
     * until something about the model changes.
     */
    private final AtomicBoolean forwardedForMissing = new AtomicBoolean();
    /** A press that found a model that would not load has; likewise. */
    private final AtomicBoolean forwardedForFailed = new AtomicBoolean();
    /** The application is quitting. Nothing opens or comes forward from then on. */
    private volatile boolean closing;

    // Marked because of the second constructor, which the preview uses; see Settings.
    @Autowired
    public SettingsWindow(Settings settings, ModelStore models, SpeechEngine engine,
                          HistoryStore history, HotkeyListener hotkey, TextInjector injector,
                          UpdateCheck updates, MicrophoneCapture microphone,
                          Dictionary dictionary, Snippets snippets) {
        this(settings, models, engine, new ModelActivity(models, engine), history, hotkey,
                injector, updates, microphone, dictionary, snippets);
    }

    /** For the preview, which brings an activity that does not wait a minute to retry. */
    SettingsWindow(Settings settings, ModelStore models, SpeechEngine engine,
                   ModelActivity activity, HistoryStore history, HotkeyListener hotkey,
                   TextInjector injector, UpdateCheck updates, MicrophoneCapture microphone,
                   Dictionary dictionary, Snippets snippets) {
        this.settings = settings;
        this.models = models;
        this.engine = engine;
        this.activity = activity;
        activity.onChange(this::modelNews);
        this.history = history;
        this.hotkey = hotkey;
        this.injector = injector;
        this.updates = updates;
        this.microphone = microphone;
        this.dictionary = dictionary;
        this.snippets = snippets;
    }

    /**
     * First run: with no model there is nothing the application can do, and with no Dock
     * icon there is nothing for the user to click. So it opens itself, once, on the
     * section that matters. The same when a model is on disk and would not load: that
     * used to start in silence, with the reason nowhere but the log.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        // The model loads behind the menu bar icon now, so "not ready" at this point is
        // the normal case for a few seconds. Opening the window then would do it at every
        // launch; the verdict is taken when the load has ended, however it went.
        engine.onChange(this::onEngineChange);
        onEngineChange();
    }

    /**
     * The first thing to happen when the application quits, before any bean is destroyed.
     * The engine frees its model on the way out and tells its listeners, and "no model in
     * memory" is exactly what this window opens itself for: without this, Quit queued the
     * building of a window, and its showing, in a context that was being taken down.
     */
    @EventListener(ContextClosedEvent.class)
    public void onClosing() {
        closing = true;
    }

    /**
     * The same again. Spring destroys a bean before the beans it was given, so this runs
     * before the engine's own destroy; the event above is published earlier still. Either
     * alone would do, and neither is worth relying on alone for a window that must not
     * appear during a logout.
     */
    @Override
    public void destroy() {
        closing = true;
    }

    /** On whichever thread the engine reports from. */
    private void onEngineChange() {
        if (closing) {
            return;
        }
        // Only how the load at startup ended opens the window: nothing was installed, or
        // what was configured would not load. Later on, "no model in memory" has causes
        // that are nobody's business to interrupt for: a switch that freed the old model
        // first, a switch that failed (its card says so, and the user is looking at it),
        // and the model being freed because the application is quitting.
        if (!engine.isStarting() && startupJudged.compareAndSet(false, true)
                && engine.activeModel().isEmpty()) {
            show(MODEL);
        }
        // Whatever a press ran into may be different now, so the next one that runs into
        // something may bring the window forward again.
        forwardedForMissing.set(false);
        forwardedForFailed.set(false);
        modelNews();
    }

    /**
     * A press that found no model. The window comes forward for the first one; pressing
     * again and again brings a notice from the menu bar and leaves the window, and the
     * focus, where they are.
     */
    @EventListener
    public void onModelMissing(SessionEvents.ModelMissing event) {
        if (forwardedForMissing.compareAndSet(false, true)) {
            show(MODEL);
        }
    }

    /** A press that found a model that would not load; as {@link #onModelMissing}. */
    void forwardForFailedModel() {
        if (forwardedForFailed.compareAndSet(false, true)) {
            show(MODEL);
        }
    }

    /** Opened from the menu bar. */
    public void show() {
        show(engine.isReady() || engine.isStarting() ? GENERAL : MODEL);
    }

    void show(int section) {
        if (closing) {
            return;
        }
        SwingUtilities.invokeLater(() -> open(section));
    }

    /** On the event thread. Not private so that a test can see what was asked for. */
    void open(int section) {
        if (closing || frame == null && !build()) {
            return;
        }
        refresh();
        sidebar.select(section);
        frame.setVisible(true);
        // An agent application is never the active one by itself, so toFront() alone
        // leaves the window behind whatever the user is looking at, or on another
        // display, and the first run looks as if nothing happened.
        if (Desktop.isDesktopSupported()
                && Desktop.getDesktop().isSupported(Desktop.Action.APP_REQUEST_FOREGROUND)) {
            Desktop.getDesktop().requestForeground(true);
        }
        frame.toFront();
        frame.requestFocus();
    }

    /** For tests: a frame exists, which says that a build got to its end. Event thread. */
    boolean built() {
        return frame != null;
    }

    // ---------- frame ----------

    /**
     * Builds the window, or leaves no trace of having tried.
     *
     * <p>{@code frame} used to be assigned on the first line, so a build that failed
     * further down left a frame without a sidebar behind it; every later attempt to open
     * the window skipped the build and failed on the missing half, until a restart. Now
     * the field is set last, and a failed build is undone and tried again next time.
     *
     * @return false when it could not be built; the reason is in the log
     */
    private boolean build() {
        JFrame built = null;
        try {
            built = new JFrame("Viskly");
            assemble(built);
            frame = built;
            return true;
        } catch (HeadlessException e) {
            log.info("No display, so no settings window");
        } catch (RuntimeException | LinkageError e) {
            log.error("Could not build the settings window; the next attempt starts afresh", e);
        }
        if (built != null) {
            built.dispose();
        }
        if (permissionsPoll != null) {
            permissionsPoll.stop();
        }
        sidebar = null;
        cards = null;
        deck = null;
        modelsPane = null;
        generalPane = null;
        dictionaryPane = null;
        snippetsPane = null;
        historyPane = null;
        historyList = null;
        permissionsPane = null;
        microphoneCard = null;
        accessibilityCard = null;
        permissionsPoll = null;
        return false;
    }

    private void assemble(JFrame frame) {
        frame.setDefaultCloseOperation(JFrame.HIDE_ON_CLOSE);

        // The window's content runs under the title bar, so the dark background reaches
        // the top edge and only the three round buttons float over it. Without this the
        // window wears a light grey strip that belongs to no part of the design. The
        // properties are macOS-only and ignored elsewhere, which is why there is no
        // platform check around them.
        frame.getRootPane().putClientProperty("apple.awt.fullWindowContent", true);
        frame.getRootPane().putClientProperty("apple.awt.transparentTitleBar", true);
        frame.getRootPane().putClientProperty("apple.awt.windowTitleVisible", false);

        deck = new JPanel(cards = new CardLayout());
        deck.setOpaque(false);
        generalPane = new GeneralPane(settings, microphone, updates, this::refresh,
                this::diagnostics);
        dictionaryPane = new DictionaryPane(dictionary);
        snippetsPane = new SnippetsPane(snippets);

        modelsPane = new ModelsPane(models, activity);
        deck.add(modelsPane.view(), "model");
        deck.add(generalPane.view(), "general");
        deck.add(dictionaryPane.view(), "dictionary");
        deck.add(snippetsPane.view(), "snippets");
        deck.add(historyPane(), "history");
        deck.add(permissionsPane(frame), "permissions");

        // In the order of the constants above: the index the sidebar reports is the section.
        sidebar = new Sidebar(List.of("Models", "General", "Dictionary", "Snippets", "History",
                "Permissions"), this::onSection);
        sidebar.version(version());

        JPanel root = new JPanel(new BorderLayout()) {
            private static final long serialVersionUID = 1L;

            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(Ink.VOID);
                g.fillRect(0, 0, getWidth(), getHeight());
            }
        };
        root.setOpaque(true);
        root.add(sidebar, BorderLayout.WEST);
        root.add(deck, BorderLayout.CENTER);

        frame.setContentPane(root);
        frame.setMinimumSize(new Dimension(760, 560));
        frame.setSize(new Dimension(880, 640));
        frame.setLocationRelativeTo(null);
        // Whether anybody is looking, for the threads that have news about a download:
        // they must not have to ask the event thread, and behind a closed window there is
        // nothing to read the disk for.
        frame.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentShown(ComponentEvent e) {
                showing = true;
            }

            @Override
            public void componentHidden(ComponentEvent e) {
                showing = false;
            }
        });
    }

    private void onSection(int index) {
        section = index;
        String name = switch (index) {
            case MODEL -> "model";
            case GENERAL -> "general";
            case DICTIONARY -> "dictionary";
            case SNIPPETS -> "snippets";
            case HISTORY -> "history";
            default -> "permissions";
        };
        cards.show(deck, name);
        switch (index) {
            case GENERAL -> generalPane.shown();
            case DICTIONARY -> dictionaryPane.shown();
            case SNIPPETS -> snippetsPane.shown();
            case HISTORY -> historyList.reload();
            case PERMISSIONS -> {
                refreshPermissions();
                permissionsPoll.restart();
            }
            default -> {
                // The Models section is kept current by refresh().
            }
        }
    }

    // ---------- History ----------

    private JComponent historyPane() {
        historyPane = new Pane("Kept on this machine", "History", Ink.OK);

        historyList = new HistoryList(history);
        historyList.onCopy(this::copy);
        JScrollPane scroller = Scroll.of(historyList);
        scroller.setAlignmentX(JComponent.LEFT_ALIGNMENT);
        historyPane.row(scroller, 0);

        FlatButton reveal = new FlatButton("Show the file", FlatButton.Kind.GHOST,
                e -> Parts.reveal(history.file()));
        FlatButton clear = new FlatButton("Delete everything", FlatButton.Kind.DANGER,
                e -> clearHistory());

        JPanel footer = Parts.buttons(reveal);
        footer.add(Box.createHorizontalStrut(16));
        footer.add(Parts.note("Click a dictation to copy it."));
        footer.add(Box.createHorizontalGlue());
        footer.add(clear);
        historyPane.row(footer, 20);
        return historyPane;
    }

    private void copy(Dictation dictation) {
        Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(dictation.text()), null);
    }

    private void clearHistory() {
        boolean confirmed = Ask.confirm(frame, "Delete everything?",
                "Every dictation kept on this machine goes, and there is no undo. "
                        + "The setting stays on, so new ones will still be recorded.",
                "Delete everything", true);
        if (confirmed) {
            // Off the event thread: clearing rebuilds the whole file, which for a history
            // of a year is long enough to see the window stop answering.
            Thread.ofVirtual().name("viskly-history-clear").start(() -> {
                history.clear();
                SwingUtilities.invokeLater(() -> {
                    if (historyList != null) {
                        historyList.reload();
                    }
                });
            });
        }
    }

    // ---------- Permissions ----------

    private JComponent permissionsPane(JFrame frame) {
        permissionsPane = new Pane("macOS consents", "Permissions", Ink.AMBER);

        microphoneCard = new PermissionCard("Microphone",
                "Recording. The system asks for this one by itself.",
                () -> openPane("Privacy_Microphone"));
        accessibilityCard = new PermissionCard("Accessibility",
                "Pasting the text, and Escape to cancel. Without it the transcript stays in "
                        + "the clipboard.",
                () -> {
                    // The system prompt is Apple's way of putting Viskly on the list, so
                    // there is a switch to flip when the pane opens.
                    injector.askToPaste();
                    openPane("Privacy_Accessibility");
                });

        permissionsPane.row(microphoneCard, 0);
        permissionsPane.row(accessibilityCard, 10);
        permissionsPane.row(new Hint("The shortcut itself needs no permission: Viskly sees only "
                + "that a modifier key went down or up. Accessibility works as soon as the "
                + "switch is on, with no restart."), 24);
        permissionsPane.row(Box.createVerticalGlue(), 0);

        // The answers change in System Settings, in another application, and nothing says
        // when. While this section is in view they are read again every couple of seconds,
        // so the card turns green under the user's eyes instead of after a reopen. The
        // timer stops itself as soon as the section or the window is left.
        permissionsPoll = new Timer(PERMISSIONS_POLL_MILLIS, e -> {
            if (frame.isShowing() && section == PERMISSIONS) {
                refreshPermissions();
            } else {
                permissionsPoll.stop();
            }
        });
        return permissionsPane;
    }

    /**
     * Read on every open rather than cached, and off the event thread: the microphone
     * consent is a call into AVFoundation and the Accessibility one into
     * ApplicationServices, a few milliseconds each on a good day.
     */
    private void refreshPermissions() {
        Thread.ofVirtual().name("viskly-permissions").start(() -> {
            MicrophoneStatus status = microphoneStatus();
            boolean paste = injector.canPaste();
            SwingUtilities.invokeLater(() -> showPermissions(status, paste));
        });
    }

    /** A failed read must not leave the card saying "checking" for good. */
    private MicrophoneStatus microphoneStatus() {
        try {
            return microphone.status();
        } catch (RuntimeException e) {
            log.warn("Could not read the microphone status", e);
            return new MicrophoneStatus(microphone.isOpen(), microphone.activeDevice(), false,
                    MicrophoneConsent.UNKNOWN, false);
        }
    }

    /**
     * The microphone card used to say "granted" whatever the truth was, on the grounds that
     * macOS refuses the line without the consent. It does not: the line opens and delivers
     * zeros. What is shown now is what macOS reports, and where it reports nothing, what
     * the line and the last recording have to say.
     */
    private void showPermissions(MicrophoneStatus status, boolean paste) {
        Microphones.Advice advice = Microphones.advice(status);
        Color colour = switch (advice.level()) {
            case OK -> Ink.OK;
            case WAITING -> Ink.AMBER;
            case MISSING -> Ink.ACCENT;
        };
        microphoneCard.state(colour, advice.badge(), advice.text(), advice.settings());
        accessibilityCard.granted(paste);

        boolean all = paste && advice.level() == Microphones.Level.OK;
        permissionsPane.heading(all ? "Both granted" : "Something is missing",
                all ? Ink.OK : Ink.ACCENT);
    }

    // ---------- shared ----------

    private void refresh() {
        modelsView.ask();
        if (historyList != null) {
            historyList.reload();
        }
        refreshPermissions();
    }

    /**
     * From the threads that download and load, several times a second while a transfer
     * runs. However many arrive while one reading of the disk is under way, one more
     * reading answers them all: it shows the state as it is then, not as it was reported.
     */
    private void modelNews() {
        // Behind a closed window there is nobody to read the disk for; opening refreshes.
        if (showing) {
            modelsView.ask();
        }
    }

    /** One reading of the store for everything the window says about the models. */
    private record Models(ModelsPane.View cards, ModelRows.Dictation dictation) {
    }

    /** Off the event thread. */
    private Models readModels() {
        ModelRows.Disk disk = ModelRows.Disk.read(models);
        // The reason, not just "off": no model, one on its way, one that would not load
        // and a missing shortcut are fixed in four different places.
        return new Models(ModelsPane.View.of(disk, engine, activity),
                ModelRows.dictation(disk, engine, activity, hotkey.isActive(),
                        ModifierKey.valueOf(settings.hotkey()).shortLabel()));
    }

    private void showModels(Models now) {
        if (frame == null) {
            return;
        }
        modelsPane.show(now.cards());
        sidebar.status(now.dictation().text(), ModelCard.colour(now.dictation().tone()));
    }

    /** Off the event thread: it asks macOS about the microphone and about Accessibility. */
    private String diagnostics() {
        MicrophoneStatus status;
        try {
            status = microphone.status();
        } catch (RuntimeException e) {
            log.warn("Could not read the microphone status", e);
            status = null;
        }
        return Diagnostics.text(Diagnostics.gather(engine, settings.language(), settings.hotkey(),
                hotkey.isActive(), status, !settings.microphone().isEmpty(),
                settings.injectEnabled(), injector.canPaste()));
    }

    /**
     * Through /usr/bin/open, not Desktop.browse: browse hands every URI to the default web
     * browser, which then asks whether to open System Settings before doing it.
     */
    private void openPane(String pane) {
        String uri = "x-apple.systempreferences:com.apple.preference.security?" + pane;
        try {
            new ProcessBuilder("/usr/bin/open", uri).start();
        } catch (IOException e) {
            log.warn("Could not open {}", uri, e);
        }
    }

    /**
     * The jar manifest carries the Maven version, "0.1.0-SNAPSHOT" until a release sets it.
     * The qualifier is dropped so the window says what Finder says: build-app.sh strips it
     * the same way for CFBundleShortVersionString. Absent when run from Maven.
     */
    private String version() {
        String implementation = getClass().getPackage().getImplementationVersion();
        return implementation != null
                ? "version " + implementation.replaceFirst("-SNAPSHOT$", "")
                : "dev";
    }
}
