// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

/**
 * What macOS says about this application and the microphone. The names follow
 * {@code AVAuthorizationStatus}.
 */
public enum MicrophoneConsent {

    /** Never asked. The first recording makes macOS put up its prompt. */
    NOT_DETERMINED,
    /** Forbidden by a profile or parental controls; the user cannot change it. */
    RESTRICTED,
    /** The user said no. The line still opens and delivers zeros. */
    DENIED,
    AUTHORIZED,
    /** Not macOS, or the query failed. Judge by the line and by what it delivers. */
    UNKNOWN
}
