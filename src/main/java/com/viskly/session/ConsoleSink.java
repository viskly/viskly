// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.session;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * A view of what is happening: timings, never the recognised text. Inserting into the
 * frontmost window is {@code InjectionSink}'s job, listening to the same event:
 * adding it took not one line of change in the session.
 *
 * <p>The transcript used to be printed to standard output as well, which put everything
 * the user said into any terminal the application was started from, and into whatever
 * captured that output.
 */
@Component
public class ConsoleSink {

    private static final Logger log = LoggerFactory.getLogger(ConsoleSink.class);

    @EventListener
    public void onRecordingStarted(SessionEvents.RecordingStarted event) {
        log.info("● recording");
    }

    @EventListener
    public void onTranscript(SessionEvents.TranscriptReady event) {
        log.info("✓ {} ms audio, {} ms model ({}x realtime)",
                event.audioMillis(), event.asrMillis(),
                String.format("%.1f", event.realtimeFactor()));
    }

    @EventListener
    public void onLatched(SessionEvents.RecordingLatched event) {
        log.info("● hands-free: press the shortcut again to finish, Escape to cancel");
    }

    @EventListener
    public void onCutShort(SessionEvents.RecordingCutShort event) {
        log.info("· recording ended by itself ({}), {}", event.reason(),
                event.keyHeld() ? "transcribing when the key is released" : "transcribing now");
    }

    @EventListener
    public void onBusy(SessionEvents.DictationBusy event) {
        log.info("· shortcut ignored, the previous dictation is still being transcribed");
    }

    @EventListener
    public void onMicrophoneUnavailable(SessionEvents.MicrophoneUnavailable event) {
        log.info("· shortcut ignored, no microphone is open");
    }

    @EventListener
    public void onDiscarded(SessionEvents.DictationDiscarded event) {
        log.info("· skipped ({})", event.detail());
    }

    @EventListener
    public void onNotPasted(SessionEvents.TextNotPasted event) {
        log.info("· not pasted ({})", event.cause());
    }

    @EventListener
    public void onModelLoading(SessionEvents.ModelLoading event) {
        log.info("· shortcut ignored, the model is still loading");
    }

    @EventListener
    public void onModelFailed(SessionEvents.ModelFailed event) {
        log.info("· shortcut ignored, the model did not load ({})", event.reason());
    }
}
