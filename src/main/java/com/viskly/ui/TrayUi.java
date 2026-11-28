// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Color;
import java.awt.Desktop;
import java.awt.EventQueue;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.desktop.AppReopenedListener;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BaseMultiResolutionImage;
import java.awt.image.BufferedImage;
import java.awt.image.MultiResolutionImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.viskly.audio.Recorder;
import com.viskly.config.VisklyProperties;
import com.viskly.health.Health;
import com.viskly.health.HealthChanged;
import com.viskly.health.HealthSnapshot;
import com.viskly.hotkey.ModifierKey;
import com.viskly.settings.Settings;
import com.viskly.session.LastDictation;
import com.viskly.session.SessionEvents;

/**
 * The menu bar item: proof that the application is running, and the only way to quit
 * it without going back to a terminal.
 *
 * <p>The icon is the application icon's five bars, drawn in code rather than loaded from a
 * file: five rounded rectangles are less than a resource that would still need a Retina
 * variant. The colour is a deliberate compromise: a mid grey reads on both a light and a
 * dark menu bar. A template image, which macOS tints itself ({@code
 * apple.awt.enableTemplateImages}), would read better, but a template has no colour of its
 * own and the red that says "recording" would be gone.
 *
 * <p>It is also where the application says that it cannot work. The icon is the one thing
 * of Viskly's that is always on screen, so when {@link Health} finds something missing the
 * bars turn amber, the tooltip names the first problem, and the menu lists them all at the
 * top, each one opening the section of the settings that puts it right. Grey means every
 * part is in place; the menu then says, quietly, which model and language are in use.
 */
@Component
public class TrayUi implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TrayUi.class);

    static final Color IDLE = new Color(128, 132, 130);
    static final Color ACTIVE = new Color(229, 72, 77);
    /**
     * The indicator's amber. For an instant: a press that was heard and refused. Steadily:
     * something dictation needs is missing. The two do not meet, because a press is only
     * refused while the icon is red.
     */
    static final Color AMBER = new Color(217, 155, 74);

    /** Long enough to catch the eye, short enough not to look like a new state. */
    private static final int BLINK_MILLIS = 700;
    /** A dead microphone and an impatient thumb should not fill Notification Centre. */
    static final long SAME_NOTICE_NANOS = 10_000_000_000L;
    /**
     * How long quitting may take before the process is ended regardless. Closing waits for
     * a transcription or a model load that is in flight, which is right for the second or
     * two they usually have left and wrong for the minute a long recording can take: by
     * then the icon has gone and there is nothing left to quit from.
     */
    static final long QUIT_PATIENCE_MILLIS = 5_000;

    /** The things said by notification that a press can run into again and again. */
    private enum Notice { MICROPHONE, MODEL_MISSING, MODEL_LOADING, MODEL_FAILED }

    /** Menu bar height, in points. */
    private static final int SIZE = 22;
    /** Bar heights in points, in the proportions of the bars in scripts/icon.png. */
    private static final double[] BARS = {4.3, 8.7, 14, 8.7, 4.3};
    private static final double BAR_WIDTH = 2.4;
    private static final double BAR_PITCH = 4.0;

    private final ConfigurableApplicationContext context;
    private final Settings settings;
    private final VisklyProperties props;
    private final SettingsWindow window;
    private final LastDictation last;
    private final Health health;

    private volatile boolean running;
    private TrayIcon icon;
    private PopupMenu menu;
    private MenuItem hint;
    /** What the menu currently says about health, above the hint. Event thread only. */
    private final List<MenuItem> healthItems = new ArrayList<>();
    /** Orders "a dictation began" against "the health changed": both repaint the icon. */
    private final Object look = new Object();
    /** A dictation is in progress and owns the icon. Under {@link #look}. */
    private boolean busy;
    /** Under {@link #look}. */
    private HealthSnapshot condition = HealthSnapshot.UNKNOWN;
    /** The colour the icon is meant to have; a blink returns to it. */
    private volatile Color state = IDLE;
    /** One timer, reused: a blink that is interrupted restarts it instead of adding another. */
    private javax.swing.Timer blink;
    /** The recording in progress is hands-free, so the menu says how it ends. */
    private volatile boolean handsFree;
    private final LongSupplier nanos;
    /** Where a notice goes: the menu bar item, except in tests, which have none. */
    private final BiConsumer<String, String> notices;
    /** When each kind of notice was last shown. Guarded by itself. */
    private final Map<Object, Long> noticed = new HashMap<>();
    private final AtomicBoolean quitting = new AtomicBoolean();

    // Marked because of the second constructor, which tests use; see Settings.
    @Autowired
    public TrayUi(ConfigurableApplicationContext context, Settings settings,
                  VisklyProperties props, SettingsWindow window, LastDictation last,
                  Health health) {
        this(context, settings, props, window, last, health, System::nanoTime, null);
    }

    /** For tests: a clock that can be moved, and the notices caught instead of displayed. */
    TrayUi(ConfigurableApplicationContext context, Settings settings,
           VisklyProperties props, SettingsWindow window, LastDictation last,
           Health health, LongSupplier nanos, BiConsumer<String, String> notices) {
        this.health = health;
        this.context = context;
        this.settings = settings;
        this.props = props;
        this.window = window;
        this.last = last;
        this.nanos = nanos;
        this.notices = notices != null ? notices : this::display;
    }

    @Override
    public void start() {
        running = true;
        installQuitHandler();
        installReopenHandler();
        if (!SystemTray.isSupported()) {
            log.warn("This system has no menu bar for applications: skipping the icon");
            return;
        }
        try {
            menu = new PopupMenu();

            hint = new MenuItem(hintText());
            hint.setEnabled(false);
            // The settings are saved from more threads than the event thread, the one
            // that loads a model among them, and a menu is changed on the event thread
            // only. And what the line says is not always the shortcut: see relabel().
            settings.onChange(s -> relabel());
            menu.add(hint);
            menu.addSeparator();

            // Both act on the application that was in front before the menu opened. A
            // menu bar menu does not bring its owner forward, so that application is still
            // the frontmost one when the action runs; LastDictation waits out the menu's
            // closing and does the work off this thread.
            MenuItem paste = new MenuItem("Paste last dictation");
            paste.addActionListener(e -> last.paste());
            MenuItem copy = new MenuItem("Copy last dictation");
            copy.addActionListener(e -> last.copy());
            paste.setEnabled(last.available());
            copy.setEnabled(last.available());
            // Greyed out until there is one: an item that does nothing when chosen reads
            // as broken, and at launch there is nothing to paste.
            last.onChange(() -> EventQueue.invokeLater(() -> {
                paste.setEnabled(last.available());
                copy.setEnabled(last.available());
            }));
            menu.add(paste);
            menu.add(copy);
            menu.addSeparator();

            MenuItem open = new MenuItem("Settings…");
            open.addActionListener(e -> window.show());
            menu.add(open);

            MenuItem quit = new MenuItem("Quit Viskly");
            quit.addActionListener(e -> quit(() -> System.exit(0)));
            menu.add(quit);

            icon = new TrayIcon(glyph(IDLE), "Viskly", menu);
            icon.setImageAutoSize(true);
            // The nearest thing AWT has to "the menu is about to open", and it is not
            // that: the press arrives together with the menu. It still means the user is
            // looking, so it asks for a check, and Health's own slow timer covers the
            // rest. Asking only releases a permit; nothing is read on this thread.
            icon.addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    health.refreshSoon();
                }
            });
            SystemTray.getSystemTray().add(icon);
            blink = new javax.swing.Timer(BLINK_MILLIS, e -> show(state));
            blink.setRepeats(false);
        } catch (Exception e) {
            log.warn("Could not add the menu bar icon: carrying on without it", e);
            icon = null;
        }
    }

    @EventListener
    public void onRecordingStarted(SessionEvents.RecordingStarted event) {
        busy(ACTIVE, "Viskly: recording");
    }

    /**
     * Hands-free has no key to let go of, so the two places that explain the shortcut say
     * how this recording ends instead of how the next one starts.
     */
    @EventListener
    public void onLatched(SessionEvents.RecordingLatched event) {
        String key = ModifierKey.valueOf(settings.hotkey()).shortLabel();
        busy(ACTIVE, "Viskly: recording hands-free, press " + key + " to finish");
        handsFree = true;
        relabel();
    }

    @EventListener
    public void onRecordingStopped(SessionEvents.RecordingStopped event) {
        handsFree = false;
        relabel();
        busy(ACTIVE, "Viskly: transcribing");
    }

    @EventListener
    public void onTranscript(SessionEvents.TranscriptReady event) {
        idle();
    }

    @EventListener
    public void onDiscarded(SessionEvents.DictationDiscarded event) {
        idle();
    }

    private void idle() {
        handsFree = false;
        relabel();
        synchronized (look) {
            busy = false;
            paint(idleColor(condition), idleTooltip(condition));
        }
    }

    /** A dictation has the icon: recording wins over anything health has to say. */
    private void busy(Color color, String tooltip) {
        synchronized (look) {
            busy = true;
            paint(color, tooltip);
        }
    }

    /**
     * On Health's own thread. The icon changes at once unless a dictation has it, in which
     * case {@link #idle()} picks the new condition up when that ends; the menu changes
     * either way.
     */
    @EventListener
    public void onHealth(HealthChanged event) {
        HealthSnapshot now = event.health();
        synchronized (look) {
            condition = now;
            if (!busy) {
                paint(idleColor(now), idleTooltip(now));
            }
        }
        EventQueue.invokeLater(() -> list(now));
    }

    /** Grey when every part is in place, amber when one is not, however badly. */
    static Color idleColor(HealthSnapshot health) {
        return health.level() == HealthSnapshot.Level.OK ? IDLE : AMBER;
    }

    /** Room for one problem: the first, which is the worst. */
    static String idleTooltip(HealthSnapshot health) {
        return health.first().map(problem -> "Viskly: " + problem.message()).orElse("Viskly");
    }

    /**
     * One line of the menu's health part.
     *
     * @param section what choosing it opens, as {@link SettingsWindow#show(int)} takes it;
     *                negative for a line that only informs and is greyed out
     */
    record Line(String label, int section) {
    }

    /**
     * What the top of the menu says: every problem, or with none the model and language
     * in use, or nothing at all before the first check.
     */
    static List<Line> lines(HealthSnapshot health) {
        if (!health.problems().isEmpty()) {
            return health.problems().stream()
                    .map(problem -> new Line(problem.message(), section(problem.fix())))
                    .toList();
        }
        return health.status().isBlank() ? List.of() : List.of(new Line(health.status(), -1));
    }

    private static int section(HealthSnapshot.Fix fix) {
        return switch (fix) {
            case MODELS -> SettingsWindow.MODEL;
            case GENERAL -> SettingsWindow.GENERAL;
            case PERMISSIONS -> SettingsWindow.PERMISSIONS;
            case NONE -> -1;
        };
    }

    /** On the event thread: replaces the health part of the menu, which sits at the top. */
    private void list(HealthSnapshot health) {
        if (menu == null) {
            return;
        }
        try {
            healthItems.forEach(menu::remove);
            healthItems.clear();
            List<Line> lines = lines(health);
            for (Line line : lines) {
                MenuItem item = new MenuItem(line.label());
                if (line.section() < 0) {
                    item.setEnabled(false);
                } else {
                    item.addActionListener(e -> window.show(line.section()));
                }
                menu.insert(item, healthItems.size());
                healthItems.add(item);
            }
            if (!health.problems().isEmpty()) {
                // Problems are things to act on and the hint below them is not. The quiet
                // status line needs no such divide: it is one more line of the same kind.
                menu.insertSeparator(healthItems.size());
                healthItems.add(menu.getItem(healthItems.size()));
            }
        } catch (RuntimeException e) {
            log.warn("Could not update the menu", e);
        }
    }

    /**
     * The microphone stopped while the user was still talking. Everything said after this
     * moment is lost, so this is worth a notification in the way a finished dictation is
     * not: the sooner they know, the less they say into nothing.
     */
    @EventListener
    public void onCutShort(SessionEvents.RecordingCutShort event) {
        handsFree = false;
        relabel();
        // Not idle(): with the key still down the dictation is not over, and whatever
        // health has to say waits until it is.
        synchronized (look) {
            paint(IDLE, "Viskly: recording stopped");
        }
        String[] notice = cutShortNotice(event.reason(), event.keyHeld(), props.audio().maxSeconds());
        notify(notice[0], notice[1]);
    }

    /**
     * No notification and no sound: nothing went wrong, the user is only a moment early.
     * The icon turns amber for an instant, which is enough to show the press was seen; the
     * indicator says the rest.
     */
    @EventListener
    public void onBusy(SessionEvents.DictationBusy event) {
        EventQueue.invokeLater(() -> {
            if (icon == null || blink == null) {
                return;
            }
            show(AMBER);
            blink.restart();
        });
    }

    @EventListener
    public void onMicrophoneUnavailable(SessionEvents.MicrophoneUnavailable event) {
        if (due(Notice.MICROPHONE)) {
            notify("Viskly has no microphone",
                    "Nothing was recorded. Choose an input in Settings > General and check the "
                            + "microphone in Settings > Permissions.");
        }
    }

    /**
     * Whether a notice of this kind may be shown now: once in ten seconds. Every one of
     * them answers a key press, a press that got no dictation is pressed again at once,
     * and the third identical notification in five seconds says nothing the first did not.
     * Each kind keeps its own time, so a different problem is still reported straight away.
     */
    private boolean due(Object kind) {
        synchronized (noticed) {
            long now = nanos.getAsLong();
            Long shown = noticed.get(kind);
            if (shown != null && now - shown < SAME_NOTICE_NANOS) {
                return false;
            }
            noticed.put(kind, now);
            return true;
        }
    }

    /** Title and text. Static and separate so the wording can be tested without a menu bar. */
    static String[] cutShortNotice(Recorder.CutShort reason, boolean keyHeld, int maxSeconds) {
        String next = keyHeld
                ? "Release the key to transcribe what was recorded."
                : "What was recorded is being transcribed.";
        return switch (reason) {
            case LIMIT -> new String[] {
                "Recording stopped at " + duration(maxSeconds),
                "That is the longest a single dictation can be. " + next};
            case DEVICE_LOST -> new String[] {
                "The microphone stopped",
                "It was unplugged or switched off. " + next};
        };
    }

    /** "5 minutes" for the default; seconds only when the limit is not a whole minute. */
    static String duration(int seconds) {
        if (seconds >= 60 && seconds % 60 == 0) {
            int minutes = seconds / 60;
            return minutes == 1 ? "1 minute" : minutes + " minutes";
        }
        return seconds == 1 ? "1 second" : seconds + " seconds";
    }

    /**
     * One of the two cases where a notification is worth the interruption: the user pressed
     * the shortcut, nothing happened, and without this they would have no idea why. An "it
     * worked" message on every dictation would be exactly the kind of noise that makes
     * people turn notifications off.
     *
     * <p>The settings window answers the same event by coming forward, once: see
     * {@link SettingsWindow#onModelMissing}. The notice therefore says where to go and not
     * that the window is opening, which from the second press on would not be true.
     */
    @EventListener
    public void onModelMissing(SessionEvents.ModelMissing event) {
        if (due(Notice.MODEL_MISSING)) {
            notify("Viskly needs a model",
                    "Dictation is off until a model is downloaded. Get one in Settings > Models.");
        }
    }

    /**
     * Said, and nothing opened: the user can do nothing about a model that is loading but
     * wait, and a settings window coming forward would suggest otherwise.
     */
    @EventListener
    public void onModelLoading(SessionEvents.ModelLoading event) {
        if (due(Notice.MODEL_LOADING)) {
            notify("Viskly is still loading its model", "Try again in a few seconds.");
        }
    }

    /**
     * A model that is there and will not load needs the Models section, where another can
     * be chosen, so the window comes forward for it as it does for a missing one: for the
     * first press, and not again until something about the model has changed.
     */
    @EventListener
    public void onModelFailed(SessionEvents.ModelFailed event) {
        if (due(Notice.MODEL_FAILED)) {
            String[] notice = modelFailedNotice(event.reason());
            notify(notice[0], notice[1]);
        }
        window.forwardForFailedModel();
    }

    @EventListener
    public void onNotPasted(SessionEvents.TextNotPasted event) {
        // By cause: a clipboard that could not be written is not the news that a paste
        // without Accessibility is, and must not be swallowed for coming soon after it.
        if (due(event.cause())) {
            String[] notice = notPastedNotice(event.cause());
            notify(notice[0], notice[1]);
        }
    }

    /** Title and text. The reason is the engine's own sentence; it may be missing. */
    static String[] modelFailedNotice(String reason) {
        String why = reason == null ? "" : reason.strip();
        if (!why.isEmpty() && !why.endsWith(".")) {
            why += ".";
        }
        return new String[] {
            "Viskly could not load its model",
            (why.isEmpty() ? "" : why + " ") + "Choose another in Settings > Models."};
    }

    /**
     * Title and text. A missing Accessibility consent used to surface as the bare "Paste
     * it yourself: Cmd+V", every time, with nothing to say that one switch would end it;
     * and a clipboard that could not be written was announced under a title claiming the
     * text was in the clipboard.
     */
    static String[] notPastedNotice(SessionEvents.TextNotPasted.Cause cause) {
        return switch (cause) {
            case NO_ACCESSIBILITY -> new String[] {
                "Viskly could not paste",
                "Viskly cannot paste without Accessibility. The text is on the clipboard: "
                        + "press Cmd+V. Open Settings > Permissions to allow it."};
            case NOT_DELIVERED -> new String[] {
                "Viskly could not paste",
                "The text is on the clipboard: press Cmd+V."};
            case CLIPBOARD_FAILED -> new String[] {
                "Viskly could not deliver the text",
                "The clipboard could not be reached. Choose Paste last dictation in the "
                        + "menu to try again."};
        };
    }

    /**
     * A system notification from the menu bar item. It is the only channel here that
     * reaches the user without a window of ours coming forward, and a window coming
     * forward is what would send the next paste to the wrong place.
     */
    private void notify(String title, String text) {
        notices.accept(title, text);
    }

    private void display(String title, String text) {
        TrayIcon target = icon;
        if (target != null) {
            target.displayMessage(title, text, TrayIcon.MessageType.WARNING);
        }
    }

    /**
     * Opening Viskly while it already runs (a double click in Finder, Spotlight, Launchpad)
     * used to do nothing visible: no Dock icon, no window, only a menu bar item that a
     * crowded menu bar or the notch can hide. The first person to try it concluded the app
     * was broken. macOS sends a running application a reopen event in that case; this
     * answers it with the settings window.
     */
    private void installReopenHandler() {
        if (!Desktop.isDesktopSupported()
                || !Desktop.getDesktop().isSupported(Desktop.Action.APP_EVENT_REOPENED)) {
            return;
        }
        Desktop.getDesktop().addAppEventListener((AppReopenedListener) event -> window.show());
    }

    /**
     * Cmd+Q, Quit from Activity Monitor and logging out all arrive as an Apple event. The
     * JDK's default handler answers it by calling System.exit on the AppKit thread, and the
     * shutdown hook then waits for AWT work that needs that same thread: removing this icon
     * blocks on the tree lock while the event thread, holding it, waits for AppKit. The
     * process hangs for good and only kill -9 ends it.
     */
    private void installQuitHandler() {
        if (!Desktop.isDesktopSupported()
                || !Desktop.getDesktop().isSupported(Desktop.Action.APP_QUIT_HANDLER)) {
            return;
        }
        Desktop.getDesktop().setQuitHandler((event, response) -> quit(response::performQuit));
    }

    /**
     * Closes the context on a thread of its own, because closing removes this icon and
     * disposes the indicator, and both need the event thread and the AppKit thread free.
     *
     * <p>The exit afterwards is not optional. A settings window that was opened once stays
     * displayable after it is hidden, and a displayable window keeps AWT's threads, and with
     * them the process, alive with no icon left to quit it from. macOS then treats that
     * process as the running instance and the next launch only brings it forward.
     */
    private void quit(Runnable exit) {
        // Quit chosen twice, or Cmd+Q after it: the first is on its way.
        if (quitting.compareAndSet(false, true)) {
            // halt, not exit. System.exit runs the shutdown hooks before it ends anything,
            // Spring's among them, and that one closes the context again: it can end up
            // waiting behind the very close that is stuck, and an exit that waits is the
            // hang this is here to end. halt runs no hook and waits for nothing. What it
            // skips is what a stuck close had not got to either: the log is flushed line
            // by line, the history is a database that survives being cut off, and a
            // download keeps its partial file.
            quit(context::close, exit, () -> Runtime.getRuntime().halt(0), QUIT_PATIENCE_MILLIS);
        }
    }

    /**
     * The quitting itself, with its parts handed in so that it can be tried without ending
     * the test that tries it.
     *
     * <p>Closing takes the lock a transcription or a model load holds, since freeing a
     * model under a native call crashes. It waited without limit: quitting while a long
     * recording was being transcribed left a process with no icon running for as long as
     * that took, and a native call that hung made it permanent. A watchdog, started before
     * the close, now ends the process when the quit has not finished in time. It is a
     * daemon, so it cannot be what keeps the process alive, and it watches the exit as
     * well as the close: an exit stuck in a shutdown hook is the same invisible process.
     *
     * @param giveUp ends the process without waiting for anything; see {@link #quit(Runnable)}
     */
    static void quit(Runnable close, Runnable exit, Runnable giveUp, long patienceMillis) {
        AtomicBoolean closed = new AtomicBoolean();
        AtomicBoolean done = new AtomicBoolean();
        Thread.ofPlatform().name("viskly-quit-watchdog").daemon().start(() -> {
            try {
                Thread.sleep(patienceMillis);
            } catch (InterruptedException e) {
                return;
            }
            if (!done.get()) {
                log.warn("Quitting did not finish in {} ms ({}). Ending the process anyway.",
                        patienceMillis, closed.get() ? "the exit is stuck"
                                : "still closing: a transcription or a model load has not returned");
                giveUp.run();
            }
        });
        Thread.ofPlatform().name("viskly-quit").start(() -> {
            try {
                close.run();
            } catch (RuntimeException | Error e) {
                // Half closed is still on the way out: with the icon possibly gone
                // already, staying is the one outcome nobody can do anything about.
                log.error("Closing failed; exiting all the same", e);
            }
            closed.set(true);
            exit.run();
            done.set(true);
        });
    }

    /**
     * What the greyed line at the top of the menu says. Hands-free has no key to let go
     * of, so while such a recording runs it says how that ends, in the key as it is now:
     * saving the settings in the middle of one used to put "Hold ... and speak" back.
     */
    String hintText() {
        // The key as it is printed on the keyboard, not the constant it is stored as.
        String key = ModifierKey.valueOf(settings.hotkey()).shortLabel();
        return handsFree ? "Recording hands-free. Press " + key + " to finish"
                : "Hold " + key + " and speak";
    }

    private void paint(Color color, String tooltip) {
        state = color;
        TrayIcon target = icon;
        if (target == null) {
            return;
        }
        target.setImage(glyph(color));
        target.setToolTip(tooltip);
    }

    /** The image alone, leaving {@link #state} as what a blink goes back to. */
    private void show(Color color) {
        TrayIcon target = icon;
        if (target != null) {
            target.setImage(glyph(color));
        }
    }

    /**
     * From any thread. The text is worked out on the event thread, when the label is set:
     * of two changes that cross, the one set last then says what is true last.
     */
    private void relabel() {
        MenuItem item = hint;
        if (item != null) {
            EventQueue.invokeLater(() -> item.setLabel(hintText()));
        }
    }

    /**
     * Both scales, because the bars are under three points wide: a single 22-pixel image
     * is stretched on a Retina menu bar and they blur into a smudge. macOS picks the variant
     * itself; the JDK hands every resolution of a {@link MultiResolutionImage} to NSImage.
     */
    private static Image glyph(Color color) {
        return new BaseMultiResolutionImage(glyph(color, 1), glyph(color, 2));
    }

    static BufferedImage glyph(Color color, int scale) {
        BufferedImage image = new BufferedImage(SIZE * scale, SIZE * scale, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.scale(scale, scale);
        g.setColor(color);
        double left = (SIZE - (BARS.length - 1) * BAR_PITCH - BAR_WIDTH) / 2;
        for (int i = 0; i < BARS.length; i++) {
            g.fill(new RoundRectangle2D.Double(left + i * BAR_PITCH, (SIZE - BARS[i]) / 2,
                    BAR_WIDTH, BARS[i], BAR_WIDTH, BAR_WIDTH));
        }
        g.dispose();
        return image;
    }

    @Override
    public void stop() {
        running = false;
        if (blink != null) {
            blink.stop();
        }
        if (icon != null) {
            SystemTray.getSystemTray().remove(icon);
            icon = null;
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }
}
