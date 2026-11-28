// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.util.Arrays;

import javax.swing.JPanel;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import com.viskly.audio.AudioLevel;
import com.viskly.audio.Recorder;
import com.viskly.health.HealthChanged;
import com.viskly.health.HealthSnapshot;
import com.viskly.hotkey.ModifierKey;
import com.viskly.ui.theme.Draw;
import com.viskly.ui.theme.Ink;
import com.viskly.settings.Settings;
import com.viskly.session.SessionEvents;

/**
 * An indicator above every window: a small pill near the bottom of the screen, visible
 * only while a dictation is running.
 *
 * <p>While recording, the bars show the <b>actual signal level from the microphone</b>,
 * not a decorative animation. That distinction is the whole point of this element: faked
 * movement looks identical whether the microphone works or is dead, so it carries no
 * information. Here, stillness means "I cannot hear you".
 *
 * <p>While transcribing, the bars turn into a smooth wave — movement without meaning,
 * because the processing time is not known in advance. A different shape and colour carry
 * the message "stop talking, wait".
 *
 * <p>Four states need words, because a colour cannot say what to do next: a hands-free
 * recording (how to end it, with no key held to let go of), a recording the microphone
 * ended by itself while the key is still down, a press that arrived while the previous
 * dictation is still with the model, and a dictation that came to nothing (why, for a
 * moment, before the pill goes). The pill grows to the right by the width of a short
 * caption for exactly as long as one of those holds, and is back to bars alone otherwise.
 *
 * <p>This window's most important property is invisible: it <b>must not take focus</b>.
 * If it did, the frontmost application would stop being frontmost and the synthetic
 * ⌘V would paste into the wrong place — the indicator would break exactly what it is
 * there to watch over.
 */
@Component
public class RecordingIndicator implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(RecordingIndicator.class);

    /**
     * A shade darker than the settings window's background. The pill floats over other
     * applications, so it has to read as separate from whatever is behind it rather than
     * as part of it.
     */
    private static final Color PILL = new Color(0x111517);
    private static final Color EDGE = new Color(0x262E30);

    /** How long "Still transcribing" stays, in frames of the meter: about a second and a half. */
    private static final int BUSY_FRAMES = 45;
    /**
     * How long the reason for a dictation that came to nothing stays before the pill
     * hides. Two words take well under a second to read; much longer and the pill is in
     * the way of the next attempt, which is what usually follows.
     */
    private static final int DISCARD_FRAMES = 45;

    enum Phase {
        HIDDEN,
        /** The key is held. */
        RECORDING,
        /** Recording with no key held, until the shortcut is pressed again. */
        HANDS_FREE,
        /** The microphone stopped by itself and the key is still down. Nothing is being heard. */
        STOPPED,
        /** The model is running. */
        WORKING,
        /** The dictation came to nothing. Says why for a moment, then the pill hides. */
        DISMISSED
    }

    private final Settings settings;
    private final AudioLevel microphone;

    private volatile boolean running;
    private JWindow window;
    private Meter meter;
    /**
     * Whether Escape would be heard. It is caught by an event tap that needs
     * Accessibility, and a caption promising a key that does nothing is worse than none.
     * False until Health has looked.
     */
    private volatile boolean escapeWorks;

    public RecordingIndicator(Settings settings, AudioLevel microphone) {
        this.settings = settings;
        this.microphone = microphone;
    }

    @Override
    public void start() {
        running = true;
        SwingUtilities.invokeLater(this::build);
    }

    private void build() {
        try {
            meter = new Meter(microphone, this::captionLeft);
            window = new JWindow();
            window.setAlwaysOnTop(true);
            // Both calls are needed: the first refuses keyboard focus, the second stops
            // the system from activating the window when it is shown.
            window.setFocusableWindowState(false);
            window.setAutoRequestFocus(false);
            window.setContentPane(meter);
            fit();
        } catch (RuntimeException | Error e) {
            log.warn("Could not build the indicator — carrying on without it", e);
            window = null;
        }
    }

    /**
     * Sizes the window to the meter, which is wider while it carries a caption, and puts
     * it back in the middle. On the event thread. Resizing does not activate a window, so
     * the pill still never takes focus: the two calls in {@link #build()} hold for its life.
     */
    private void fit() {
        if (window == null) {
            return;
        }
        Dimension size = meter.getPreferredSize();
        if (size.equals(window.getSize())) {
            return;
        }
        window.setSize(size);
        // The rounding comes from the window shape, not a transparent background.
        //
        // The version with setBackground(alpha=0) flickered over any non-empty content:
        // the panel was transparent, so Swing cleared the area to full transparency
        // before every frame and only then drew. The macOS compositor would catch that
        // intermediate state and show what was underneath for a fraction of a second.
        // Over an empty desktop there is nothing to see — hence the impression that the
        // problem only happened sometimes.
        //
        // A window with a defined shape is opaque, so that step does not exist at all.
        // The price: edges are clipped hard, without antialiasing.
        try {
            window.setShape(new RoundRectangle2D.Double(
                    0, 0, size.width, size.height, size.height, size.height));
        } catch (UnsupportedOperationException e) {
            log.debug("Window shapes unsupported — the indicator will be rectangular");
        }
        place();
    }

    /**
     * getMaximumWindowBounds() returns the area without the Dock and the menu bar, so the
     * margin is measured from the top edge of the Dock — the pill can never hide behind it.
     */
    private void place() {
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        window.setLocation(
                screen.x + (screen.width - window.getWidth()) / 2,
                screen.y + screen.height - window.getHeight() - settings.indicatorBottomMargin());
    }

    @EventListener
    public void onRecordingStarted(SessionEvents.RecordingStarted event) {
        show(Phase.RECORDING, null);
    }

    /**
     * The one state with nothing to let go of. Without the cue, someone who double-tapped
     * by accident is looking at a pill that will not go away and has no idea why.
     */
    @EventListener
    public void onLatched(SessionEvents.RecordingLatched event) {
        show(Phase.HANDS_FREE, handsFreeCaption(settings.hotkey()));
    }

    /**
     * With the key still down the dictation is not over, but the bars must stop claiming
     * that anything is being heard. With no key held the session transcribes at once and
     * {@link SessionEvents.RecordingStopped} is already on its way; the menu bar says why.
     */
    @EventListener
    public void onCutShort(SessionEvents.RecordingCutShort event) {
        if (event.keyHeld()) {
            show(Phase.STOPPED, stoppedCaption(event.reason()));
        }
    }

    @EventListener
    public void onRecordingStopped(SessionEvents.RecordingStopped event) {
        show(Phase.WORKING, null);
    }

    /** The press was heard and refused: a caption for a moment, no sound, no window. */
    @EventListener
    public void onBusy(SessionEvents.DictationBusy event) {
        SwingUtilities.invokeLater(() -> {
            // Only over the wave. In the instant between the transcript and its delivery
            // the pill is already gone, and bringing it back to say "wait" would outlast
            // the wait.
            if (window != null && window.isVisible()) {
                meter.nudge(busyCaption(escapeWorks), BUSY_FRAMES);
                fit();
            }
        });
    }

    @EventListener
    public void onTranscript(SessionEvents.TranscriptReady event) {
        show(Phase.HIDDEN, null);
    }

    /**
     * The pill used to hide the instant a dictation was discarded, whatever the reason,
     * and the reason reached only the log: a tap that was too short, a microphone that
     * delivered nothing and a model that failed all looked like a key that had not been
     * heard. Now it stays for a moment to say which.
     *
     * <p>Nothing here shows the window, it is only ever kept: the caption is for someone
     * who was already looking at the pill, and a window that appears is one more chance
     * to take focus.
     */
    @EventListener
    public void onDiscarded(SessionEvents.DictationDiscarded event) {
        String caption = discardCaption(event.reason());
        if (caption == null) {
            show(Phase.HIDDEN, null);
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (window == null) {
                return;
            }
            if (!window.isVisible()) {
                hide();
                return;
            }
            meter.dismiss(caption, DISCARD_FRAMES);
            fit();
        });
    }

    /** On the event thread, told by the meter that a caption has left by itself. */
    private void captionLeft() {
        if (meter.dismissed()) {
            hide();
        } else {
            fit();
        }
    }

    /** On the event thread. */
    private void hide() {
        if (window == null) {
            return;
        }
        meter.idle();
        window.setVisible(false);
        fit();
    }

    /**
     * What to say before the pill goes, or null to go at once.
     *
     * <p>Escape says nothing. The user pressed it themselves and knows what they did; the
     * pill vanishing at that instant is the confirmation, and holding it on screen for a
     * second and a half to say "Cancelled" would make the one action meant to get out of
     * the way feel slow.
     */
    static String discardCaption(SessionEvents.DictationDiscarded.Reason reason) {
        return switch (reason) {
            case CANCELLED -> null;
            case TOO_SHORT -> "Too short";
            case NOTHING_HEARD -> "Nothing heard";
            case SILENT_MICROPHONE -> "No sound from the microphone";
            case NOTHING_LEFT -> "Nothing to paste";
            case ERROR -> "Could not transcribe, see the log";
        };
    }

    @EventListener
    public void onHealth(HealthChanged event) {
        escapeWorks = !event.health().has(HealthSnapshot.Kind.NO_ACCESSIBILITY);
    }

    /**
     * The one place the pill mentions Escape. Someone who has just pressed the shortcut
     * and been refused is waiting on a transcription they may no longer want, and this
     * caption is already on screen for them; the wave by itself stays wordless.
     */
    static String busyCaption(boolean escapeWorks) {
        return escapeWorks ? "Still transcribing, Esc cancels" : "Still transcribing";
    }

    /** The symbol printed on the key, without the side: the user has just pressed it twice. */
    static String handsFreeCaption(String hotkey) {
        return "Press " + ModifierKey.valueOf(hotkey).symbol() + " to finish";
    }

    static String stoppedCaption(Recorder.CutShort reason) {
        return switch (reason) {
            case LIMIT -> "Limit reached, release the key";
            case DEVICE_LOST -> "Microphone lost, release the key";
        };
    }

    private void show(Phase phase, String caption) {
        SwingUtilities.invokeLater(() -> {
            if (window == null) {
                return;
            }
            if (phase == Phase.HIDDEN) {
                hide();
                return;
            }
            meter.set(phase, caption);
            fit();
            if (!window.isVisible()) {
                place();
                window.setVisible(true);
            }
        });
    }

    @Override
    public void stop() {
        running = false;
        SwingUtilities.invokeLater(() -> {
            if (window != null) {
                meter.idle();
                window.dispose();
            }
        });
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * Drawn by hand: a dot and 18 rectangles is less code than any Swing component.
     *
     * <p>One timer for the life of the meter, running only while the pill shows. The
     * caption that goes away by itself is counted in that timer's frames instead of being
     * given a timer of its own, so there is nothing more to stop when the pill hides.
     */
    static final class Meter extends JPanel {

        private static final long serialVersionUID = 1L;

        private static final int BARS = 18;
        private static final int BAR_W = 3;
        private static final int GAP = 4;
        private static final int DOT = 8;
        /** Room for the dot on the left; the right side only needs breathing space. */
        private static final int PAD_LEFT = 42;
        private static final int PAD_RIGHT = 22;
        private static final int CAPTION_GAP = 14;
        private static final int HEIGHT = 44;
        private static final int MAX_BAR = 22;
        private static final int MIN_BAR = 3;
        private static final int BARS_W = BARS * (BAR_W + GAP) - GAP;

        private final transient AudioLevel source;
        private final transient Timer clock;
        private final transient Runnable resized;
        private final float[] history = new float[BARS];

        private Phase phase = Phase.HIDDEN;
        private double wave;
        /** What the phase itself has to say, or null. */
        private String caption;
        /** Said over it for a moment, or null. */
        private String nudge;
        private int nudgeFrames;

        /** @param resized called on the event thread when a caption left by itself */
        Meter(AudioLevel source, Runnable resized) {
            this(source, resized, true);
        }

        /**
         * @param selfDriven false in tests that count frames by calling {@link #tick()}:
         *                   the timer still starts and stops, but a frame of its own in
         *                   between two counted ones would make the count wrong
         */
        Meter(AudioLevel source, Runnable resized, boolean selfDriven) {
            this.source = source;
            this.resized = resized;
            // Opaque: it was the lack of this that caused the flicker.
            setOpaque(true);
            setBackground(PILL);
            // 30 frames per second: smooth to the eye, and 18 rectangles cost nothing
            // even when the model is about to take half the cores.
            this.clock = new Timer(33, e -> {
                if (selfDriven) {
                    tick();
                }
            });
        }

        void tick() {
            if (nudge != null && --nudgeFrames <= 0) {
                nudge = null;
                repaint();
                resized.run();
            }
            if (phase == Phase.RECORDING || phase == Phase.HANDS_FREE) {
                // Shift the history left and append the current reading on the right —
                // that is what makes it look like a scrolling wave.
                System.arraycopy(history, 1, history, 0, BARS - 1);
                history[BARS - 1] = source.level();
            } else if (phase == Phase.WORKING) {
                wave += 0.22;
                for (int i = 0; i < BARS; i++) {
                    double v = Math.sin(wave - i * 0.42);
                    history[i] = (float) (0.18 + 0.42 * (0.5 + 0.5 * v));
                }
            }
            // Repaint the bar strip alone. The background, the border and the dot are
            // static, so redrawing them thirty times a second was pure waste.
            repaint(PAD_LEFT - 1, 0, BARS_W + 2, HEIGHT);
        }

        void set(Phase next, String caption) {
            // Going hands-free is the same recording carrying on: the bars keep what they
            // have. Every other way into a phase starts from flat.
            boolean sameRecording = phase == Phase.RECORDING && next == Phase.HANDS_FREE;
            if (!sameRecording && next != Phase.WORKING) {
                Arrays.fill(history, 0f);
            }
            this.phase = next;
            this.caption = caption;
            this.nudge = null;
            if (!clock.isRunning()) {
                clock.start();
            }
            repaint();
        }

        /**
         * The dictation is over and nothing came of it: flat grey bars and the reason,
         * for {@code frames} ticks. After that {@link #dismissed()} is true and the owner
         * is told through the same callback as for any caption that leaves by itself, so
         * the wait costs no timer of its own.
         */
        void dismiss(String text, int frames) {
            if (phase == Phase.HIDDEN) {
                return;
            }
            set(Phase.DISMISSED, null);
            nudge(text, frames);
        }

        /** True once the reason has been shown for its time: there is nothing left to show. */
        boolean dismissed() {
            return phase == Phase.DISMISSED && nudge == null;
        }

        /** A caption over the current one that removes itself after {@code frames} ticks. */
        void nudge(String text, int frames) {
            if (phase == Phase.HIDDEN) {
                return;
            }
            nudge = text;
            nudgeFrames = frames;
            repaint();
        }

        void idle() {
            clock.stop();
            phase = Phase.HIDDEN;
            caption = null;
            nudge = null;
            Arrays.fill(history, 0f);
        }

        boolean animating() {
            return clock.isRunning();
        }

        String shownCaption() {
            return nudge != null ? nudge : caption;
        }

        @Override
        public Dimension getPreferredSize() {
            String text = shownCaption();
            int words = text == null ? 0
                    : CAPTION_GAP + getFontMetrics(Ink.body(12)).stringWidth(text);
            return new Dimension(PAD_LEFT + BARS_W + words + PAD_RIGHT, HEIGHT);
        }

        @Override
        protected void paintComponent(Graphics g) {
            Graphics2D g2 = Draw.smooth((Graphics2D) g.create());

            int w = getWidth();
            int h = getHeight();

            // The window shape clips the corners, so a plain rectangle fills the
            // background — that way repainting the strip alone leaves no bright seams.
            g2.setColor(PILL);
            g2.fillRect(0, 0, w, h);
            Draw.strokeRound(g2, EDGE, 0, 0, w, h, h);

            boolean working = phase == Phase.WORKING;
            // Both mean "nothing is being heard": the same grey, told apart by the caption.
            boolean stopped = phase == Phase.STOPPED || phase == Phase.DISMISSED;

            // The dot says which state this is without any text to read: red while the
            // microphone is open, amber while the model runs, grey when the microphone
            // has stopped and nothing is happening until the key comes up, or when the
            // dictation is over and came to nothing.
            g2.setColor(working ? Ink.AMBER : stopped ? Ink.FAINT : Ink.ACCENT);
            g2.fillOval(18, (h - DOT) / 2, DOT, DOT);
            if (phase == Phase.HANDS_FREE) {
                // A ring around the dot: the recording is held open by the application,
                // not by a finger. It is what tells the two recording states apart at a
                // glance, for someone who has stopped reading the caption.
                g2.setColor(Ink.ACCENT);
                g2.setStroke(new BasicStroke(1.2f));
                g2.draw(new Ellipse2D.Float(18 - 3.5f, (h - DOT) / 2f - 3.5f, DOT + 7, DOT + 7));
            }

            // White bars while recording, because they are showing a real measurement and
            // should be the brightest thing here. Amber while transcribing, matching the
            // dot, because that movement means nothing beyond "still working".
            g2.setColor(working ? Ink.AMBER : stopped ? Ink.FAINT : Ink.IVORY);
            for (int i = 0; i < BARS; i++) {
                int bar = MIN_BAR + Math.round(history[i] * (MAX_BAR - MIN_BAR));
                float x = PAD_LEFT + i * (BAR_W + GAP);
                Draw.fillRound(g2, g2.getColor(), x, (h - bar) / 2f, BAR_W, bar, BAR_W);
            }

            String text = shownCaption();
            if (text != null) {
                Draw.text(g2, text, Ink.body(12), Ink.MUTED,
                        PAD_LEFT + BARS_W + CAPTION_GAP, h / 2);
            }

            g2.dispose();
        }
    }
}
