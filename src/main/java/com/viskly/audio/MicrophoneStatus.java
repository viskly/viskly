// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

/**
 * The truth about the microphone at one moment, for the Permissions pane and the device
 * picker.
 *
 * @param lineOpen            an input line is open; false means every dictation is refused
 * @param device              the input in use by name; empty for the system default
 * @param fallback            the device chosen in the settings could not be opened and the
 *                            system default is used in its place
 * @param consent             what macOS reports, read without prompting
 * @param lastRecordingSilent the last recording was nothing but zeros. A real microphone
 *                            never does that, not even in a quiet room; a line macOS has
 *                            muted for lack of consent does exactly that.
 */
public record MicrophoneStatus(boolean lineOpen, String device, boolean fallback,
                               MicrophoneConsent consent, boolean lastRecordingSilent) {

    /**
     * Whether a dictation can be expected to hear the user. The consent decides when macOS
     * gives a clear answer. When it cannot be read, the only evidence left is whether the
     * line delivers anything but zeros.
     */
    public boolean usable() {
        if (!lineOpen) {
            return false;
        }
        return switch (consent) {
            case AUTHORIZED -> true;
            case UNKNOWN -> !lastRecordingSilent;
            case NOT_DETERMINED, RESTRICTED, DENIED -> false;
        };
    }
}
