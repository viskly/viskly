// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.Color;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.event.MouseEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

import com.viskly.session.SessionEvents.DictationDiscarded.Reason;
import com.viskly.config.VisklyProperties;
import com.viskly.history.HistoryStore;
import com.viskly.settings.Settings;
import com.viskly.ui.RecordingIndicator.Meter;
import com.viskly.ui.RecordingIndicator.Phase;
import com.viskly.ui.theme.Draw;
import com.viskly.ui.theme.Ink;
import com.viskly.ui.theme.Scroll;

/**
 * A developer tool, not a test: draws the history list and the recording pill in each of
 * their states into PNG files, so a change to either can be looked at without starting
 * Viskly. Starting Viskly to look at a pixel means a live shortcut, an open microphone and
 * the real ~/.viskly.
 *
 * <p>None of that is touched here. {@code user.home} is pointed at a temporary directory
 * before anything reads it, the history is seeded there, nothing is shown on screen (the
 * components are laid out in a frame that is never made visible and painted into images),
 * and the pointer and the keyboard are simulated by dispatching events.
 *
 * <p>Run it from the IDE, or after {@code mvn test-compile} with the test classpath:
 * {@code java -Dapple.awt.UIElement=true -cp ... com.viskly.ui.UiShots <output directory>}.
 * The menu bar item's glyph is drawn here, in each of its colours; its menu cannot be,
 * because the menu belongs to AppKit.
 */
public final class UiShots {

    private static final int SCALE = 2;

    private UiShots() {
    }

    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "target/ui-shots");
        Files.createDirectories(out);
        Path home = Files.createTempDirectory("viskly-ui-shots");
        // First, before Settings, HistoryStore or anything else asks where home is.
        System.setProperty("user.home", home.toString());

        Settings settings = new Settings(new VisklyProperties(
                home.resolve("model.bin"), "pl", 0,
                new VisklyProperties.Hotkey("RIGHT_COMMAND"),
                new VisklyProperties.Audio(16_000, 300, 300),
                new VisklyProperties.Inject(true, 40, 200),
                new VisklyProperties.Ui(40),
                new VisklyProperties.Asr(true, 96, false)));
        seed(home.resolve(".viskly").resolve("history.db"));
        HistoryStore history = new HistoryStore(settings);

        history(history, out);
        pill(out);
        discards(out);
        tray(out);

        history.destroy();
        System.out.println("Written to " + out.toAbsolutePath());
        System.exit(0);
    }

    // ---------- history ----------

    private static final String[] SENTENCES = {
        "Zadzwoń do dentysty w sprawie czwartkowej wizyty i zapytaj, czy da się ją przesunąć na rano.",
        "Jutro jadę do Łodzi, wracam w piątek wieczorem.",
        "The quarterly numbers are in the shared folder, the summary is on the first page.",
        "Remind me to renew the domain before the end of the month.",
        "Kup mleko, chleb i coś na obiad.",
        "Reply to Marta: yes, Tuesday at ten works, I will bring the printed contract.",
        "Notatka: w Łodzi spotkanie przeniesione z sali 12 do sali 4.",
        "Short one.",
        "This one is long enough that it cannot possibly fit on a single line of the card, so it has "
                + "to end in an ellipsis rather than run under the word count on the right.",
        "Growth was 100% this year, which nobody expected.",
    };

    /** Straight into the file, because the store stamps rows with the present moment. */
    private static void seed(Path db) throws Exception {
        Files.createDirectories(db.getParent());
        Instant now = Instant.now();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db)) {
            c.createStatement().executeUpdate("""
                    CREATE TABLE dictation (
                      id           INTEGER PRIMARY KEY AUTOINCREMENT,
                      at           INTEGER NOT NULL,
                      text         TEXT    NOT NULL,
                      audio_millis INTEGER NOT NULL,
                      asr_millis   INTEGER NOT NULL
                    )""");
            try (PreparedStatement s = c.prepareStatement(
                    "INSERT INTO dictation (at, text, audio_millis, asr_millis) VALUES (?, ?, ?, ?)")) {
                for (int i = 0; i < 260; i++) {
                    s.setLong(1, now.minus(Duration.ofMinutes(37L * i)).toEpochMilli());
                    s.setString(2, SENTENCES[i % SENTENCES.length]);
                    s.setInt(3, 1500 + 400 * (i % 7));
                    s.setInt(4, 300);
                    s.executeUpdate();
                }
            }
        }
    }

    private static void history(HistoryStore history, Path out) throws Exception {
        JFrame[] frame = new JFrame[1];
        HistoryList[] list = new HistoryList[1];
        JScrollPane[] scroll = new JScrollPane[1];
        SwingUtilities.invokeAndWait(() -> {
            // Built the way the settings window builds it: no arguments, the store through
            // the bridge, the list inside the theme's scroll pane.
            HistoryList.source(history);
            list[0] = new HistoryList();
            scroll[0] = Scroll.of(list[0]);
            JPanel root = new JPanel(new java.awt.BorderLayout());
            root.setBackground(Ink.VOID);
            root.setBorder(BorderFactory.createEmptyBorder(32, 40, 32, 40));
            root.add(scroll[0]);
            frame[0] = new JFrame("History");
            frame[0].setContentPane(root);
            frame[0].setSize(new Dimension(700, 560));
            frame[0].addNotify();
            frame[0].validate();
            list[0].reload(history.recent(200));
        });
        settle();
        shot(frame[0].getContentPane(), out, "history-list");

        JComponent first = card(list[0], 0);
        JComponent second = card(list[0], 1);
        pointer(second, MouseEvent.MOUSE_ENTERED, 200);
        pointer(second, MouseEvent.MOUSE_MOVED, 200);
        shot(frame[0].getContentPane(), out, "history-hover");

        pointer(second, MouseEvent.MOUSE_PRESSED, 200);
        shot(frame[0].getContentPane(), out, "history-copied");
        pointer(second, MouseEvent.MOUSE_EXITED, 200);

        pointer(first, MouseEvent.MOUSE_ENTERED, first.getWidth() - 20);
        pointer(first, MouseEvent.MOUSE_MOVED, first.getWidth() - 20);
        shot(frame[0].getContentPane(), out, "history-hover-cross");
        pointer(first, MouseEvent.MOUSE_PRESSED, first.getWidth() - 20);
        shot(frame[0].getContentPane(), out, "history-delete-asked");
        pointer(first, MouseEvent.MOUSE_PRESSED, first.getWidth() - 20);
        settle();
        shot(frame[0].getContentPane(), out, "history-after-delete");

        JTextField search = find(scroll[0].getColumnHeader(), JTextField.class);
        type(search, "łodzi");
        shot(frame[0].getContentPane(), out, "history-search");
        type(search, "100%");
        shot(frame[0].getContentPane(), out, "history-search-percent");
        type(search, "nothing says this");
        shot(frame[0].getContentPane(), out, "history-search-empty");
        type(search, "");
        SwingUtilities.invokeAndWait(frame[0]::dispose);
    }

    private static JComponent card(HistoryList list, int index) throws Exception {
        JComponent[] found = new JComponent[1];
        SwingUtilities.invokeAndWait(() -> {
            List<JComponent> cards = new ArrayList<>();
            for (java.awt.Component child : list.getComponents()) {
                if (child instanceof JComponent c && c.isFocusable()) {
                    cards.add(c);
                }
            }
            found[0] = cards.get(index);
        });
        return found[0];
    }

    private static void pointer(JComponent target, int id, int x) throws Exception {
        SwingUtilities.invokeAndWait(() -> target.dispatchEvent(new MouseEvent(
                target, id, System.currentTimeMillis(), 0, x, 20, 1, false, MouseEvent.BUTTON1)));
    }

    private static void type(JTextField field, String text) throws Exception {
        SwingUtilities.invokeAndWait(() -> field.setText(text));
        settle();
    }

    /** Past the search pause and the lookup behind it. */
    private static void settle() throws Exception {
        Thread.sleep(700);
        SwingUtilities.invokeAndWait(() -> { });
    }

    private static <T> T find(Container root, Class<T> type) {
        for (java.awt.Component child : root.getComponents()) {
            if (type.isInstance(child)) {
                return type.cast(child);
            }
            if (child instanceof Container inner) {
                T found = find(inner, type);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    // ---------- pill ----------

    private static void pill(Path out) throws Exception {
        float[] speech = {0.1f, 0.3f, 0.7f, 0.9f, 0.5f, 0.2f, 0.6f, 1f, 0.8f, 0.4f, 0.15f, 0.05f,
            0.3f, 0.75f, 0.95f, 0.6f, 0.35f, 0.2f};
        int[] at = {0};
        SwingUtilities.invokeAndWait(() -> {
            try {
                Meter meter = new Meter(() -> speech[at[0]++ % speech.length], () -> { });

                meter.set(Phase.RECORDING, null);
                tick(meter, 18);
                pillShot(meter, out, "pill-recording");

                meter.set(Phase.HANDS_FREE, RecordingIndicator.handsFreeCaption("RIGHT_COMMAND"));
                tick(meter, 5);
                pillShot(meter, out, "pill-hands-free");

                meter.set(Phase.STOPPED,
                        RecordingIndicator.stoppedCaption(com.viskly.audio.Recorder.CutShort.LIMIT));
                tick(meter, 1);
                pillShot(meter, out, "pill-stopped-limit");

                meter.set(Phase.WORKING, null);
                tick(meter, 12);
                pillShot(meter, out, "pill-transcribing");

                meter.nudge(RecordingIndicator.busyCaption(false), 45);
                tick(meter, 4);
                pillShot(meter, out, "pill-busy");

                meter.nudge(RecordingIndicator.busyCaption(true), 45);
                tick(meter, 4);
                pillShot(meter, out, "pill-busy-escape");
                meter.idle();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** What the pill says for a moment when a dictation came to nothing, one file per reason. */
    private static void discards(Path out) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                Meter meter = new Meter(() -> 0.6f, () -> { }, false);
                for (Reason reason : Reason.values()) {
                    String caption = RecordingIndicator.discardCaption(reason);
                    if (caption == null) {
                        continue; // Escape: the pill hides at once, there is nothing to draw
                    }
                    meter.set(Phase.RECORDING, null);
                    tick(meter, 18);
                    meter.dismiss(caption, 45);
                    tick(meter, 4);
                    pillShot(meter, out, "pill-discard-" + reason.name().toLowerCase().replace('_', '-'));
                }
                meter.idle();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    // ---------- menu bar glyph ----------

    /**
     * The glyph in its three colours, on a light and on a dark menu bar, at the Retina
     * scale and enlarged so the bars can be judged. Only the image: the icon itself and
     * its menu need a menu bar.
     */
    private static void tray(Path out) throws Exception {
        Color[] colours = {TrayUi.IDLE, TrayUi.AMBER, TrayUi.ACTIVE};
        Color[] bars = {new Color(0xE9E9EB), new Color(0x1F1F21)};
        int zoom = 4;
        int cell = 22 * 2 * zoom;
        BufferedImage image = new BufferedImage(colours.length * cell, bars.length * cell,
                BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        for (int row = 0; row < bars.length; row++) {
            g.setColor(bars[row]);
            g.fillRect(0, row * cell, image.getWidth(), cell);
            for (int column = 0; column < colours.length; column++) {
                g.drawImage(TrayUi.glyph(colours[column], 2), column * cell, row * cell, cell, cell, null);
            }
        }
        g.dispose();
        ImageIO.write(image, "png", new File(out.toFile(), "tray-glyphs-idle-amber-recording.png"));
    }

    private static void tick(Meter meter, int frames) {
        for (int i = 0; i < frames; i++) {
            meter.tick();
        }
    }

    /** Over a stand-in for somebody's desktop, clipped the way the window's shape clips it. */
    private static void pillShot(Meter meter, Path out, String name) throws Exception {
        Dimension size = meter.getPreferredSize();
        meter.setSize(size);
        int margin = 24;
        BufferedImage image = new BufferedImage((size.width + 2 * margin) * SCALE,
                (size.height + 2 * margin) * SCALE, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = Draw.smooth(image.createGraphics());
        g.scale(SCALE, SCALE);
        g.setColor(new Color(0x6B7F8C));
        g.fillRect(0, 0, size.width + 2 * margin, size.height + 2 * margin);
        g.translate(margin, margin);
        g.clip(new RoundRectangle2D.Double(0, 0, size.width, size.height, size.height, size.height));
        meter.paint(g);
        g.dispose();
        ImageIO.write(image, "png", new File(out.toFile(), name + ".png"));
    }

    private static void shot(Container content, Path out, String name) throws Exception {
        BufferedImage image = new BufferedImage(content.getWidth() * SCALE,
                content.getHeight() * SCALE, BufferedImage.TYPE_INT_RGB);
        SwingUtilities.invokeAndWait(() -> {
            // Swing lays out again by itself only inside a window that is showing, and
            // this one never is.
            content.validate();
            Graphics2D g = Draw.smooth(image.createGraphics());
            g.scale(SCALE, SCALE);
            content.paint(g);
            g.dispose();
        });
        ImageIO.write(image, "png", new File(out.toFile(), name + ".png"));
    }
}
