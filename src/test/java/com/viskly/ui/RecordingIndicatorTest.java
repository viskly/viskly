// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.viskly.audio.Recorder;
import com.viskly.ui.RecordingIndicator.Meter;
import com.viskly.ui.RecordingIndicator.Phase;

/**
 * The meter inside the pill. The window around it cannot exist without a screen, so that it
 * never takes focus is not something a test here can hold.
 */
class RecordingIndicatorTest {

    static {
        // Before anything touches AWT: on macOS a test JVM that initialises it otherwise
        // puts an icon in the Dock for as long as the tests run.
        System.setProperty("java.awt.headless", "true");
    }

    private final AtomicInteger resizes = new AtomicInteger();
    private float level = 0.8f;
    private final Meter meter = new Meter(() -> level, resizes::incrementAndGet, false);

    @Test
    void thePillIsOnlyAsWideAsTheBarsUntilItHasSomethingToSay() {
        int plain = meter.getPreferredSize().width;

        meter.set(Phase.RECORDING, null);
        assertThat(meter.getPreferredSize().width).isEqualTo(plain);

        meter.set(Phase.HANDS_FREE, "Press ⌘ to finish");
        assertThat(meter.getPreferredSize().width).isGreaterThan(plain);
        assertThat(meter.getPreferredSize().height).isEqualTo(44);

        meter.set(Phase.WORKING, null);
        assertThat(meter.getPreferredSize().width).isEqualTo(plain);
        meter.idle();
    }

    @Test
    void theTimerRunsOnlyWhileThePillShows() {
        assertThat(meter.animating()).isFalse();

        meter.set(Phase.RECORDING, null);
        meter.set(Phase.HANDS_FREE, "Press ⌘ to finish");
        meter.set(Phase.WORKING, null);
        meter.nudge("Still transcribing", 45);
        assertThat(meter.animating()).isTrue();

        meter.idle();
        assertThat(meter.animating()).as("nothing left ticking once hidden").isFalse();
        assertThat(meter.shownCaption()).isNull();
    }

    @Test
    void theBusyCaptionLeavesByItselfAndTheWindowIsToldToShrink() {
        meter.set(Phase.WORKING, null);
        int plain = meter.getPreferredSize().width;

        meter.nudge("Still transcribing", 3);
        assertThat(meter.shownCaption()).isEqualTo("Still transcribing");
        assertThat(meter.getPreferredSize().width).isGreaterThan(plain);

        meter.tick();
        meter.tick();
        assertThat(meter.shownCaption()).isEqualTo("Still transcribing");
        assertThat(resizes).hasValue(0);

        meter.tick();
        assertThat(meter.shownCaption()).isNull();
        assertThat(meter.getPreferredSize().width).isEqualTo(plain);
        assertThat(resizes).hasValue(1);
        meter.idle();
    }

    @Test
    void aSecondPressWhileBusyRestartsTheCaptionInsteadOfStackingAnother() {
        meter.set(Phase.WORKING, null);
        meter.nudge("Still transcribing", 3);
        meter.tick();
        meter.tick();

        meter.nudge("Still transcribing", 3);
        meter.tick();
        meter.tick();
        assertThat(meter.shownCaption()).isEqualTo("Still transcribing");
        meter.tick();
        assertThat(meter.shownCaption()).isNull();
        assertThat(resizes).hasValue(1);
        meter.idle();
    }

    @Test
    void aHiddenPillIsNotBroughtBackByABusyPress() {
        meter.nudge("Still transcribing", 3);

        assertThat(meter.shownCaption()).isNull();
        assertThat(meter.animating()).isFalse();
    }

    @Test
    void theNextPhaseReplacesWhateverWasBeingSaid() {
        meter.set(Phase.STOPPED, RecordingIndicator.stoppedCaption(Recorder.CutShort.LIMIT));
        assertThat(meter.shownCaption()).isEqualTo("Limit reached, release the key");

        meter.set(Phase.WORKING, null);
        assertThat(meter.shownCaption()).isNull();
        meter.idle();
    }

    @Test
    void goingHandsFreeKeepsTheLevelsAlreadyOnTheBars() {
        meter.setSize(meter.getPreferredSize());
        meter.set(Phase.RECORDING, null);
        for (int i = 0; i < 18; i++) {
            meter.tick();
        }
        int loud = brightPixels();

        meter.set(Phase.HANDS_FREE, null);
        assertThat(brightPixels()).as("the same recording, the same bars").isEqualTo(loud);

        meter.set(Phase.STOPPED, null);
        assertThat(brightPixels()).as("nothing is being heard any more").isLessThan(loud);
        meter.idle();
    }

    @Test
    void theCaptionsNameTheKeyAndTheReason() {
        assertThat(RecordingIndicator.handsFreeCaption("RIGHT_COMMAND")).isEqualTo("Press ⌘ to finish");
        assertThat(RecordingIndicator.handsFreeCaption("LEFT_SHIFT")).isEqualTo("Press ⇧ to finish");
        assertThat(RecordingIndicator.handsFreeCaption("FN")).isEqualTo("Press fn to finish");
        assertThat(RecordingIndicator.stoppedCaption(Recorder.CutShort.DEVICE_LOST))
                .isEqualTo("Microphone lost, release the key");
    }

    /** Pixels of the bar colours, ivory or the grey of a stopped recording. */
    private int brightPixels() {
        BufferedImage image = new BufferedImage(meter.getWidth(), meter.getHeight(),
                BufferedImage.TYPE_INT_RGB);
        meter.paint(image.getGraphics());
        int count = 0;
        // The bar strip only: from where the bars begin to the right padding.
        for (int x = 42; x < meter.getWidth() - 22; x++) {
            for (int y = 0; y < image.getHeight(); y++) {
                if ((image.getRGB(x, y) & 0xFF) > 0x60) {
                    count++;
                }
            }
        }
        return count;
    }
}
