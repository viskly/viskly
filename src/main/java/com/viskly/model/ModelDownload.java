// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.model;

/**
 * Progress of a model download, in the terms the window needs to draw it.
 *
 * @param modelId  the catalogue id being fetched; empty while a file from disk is installed
 * @param received bytes on disk so far, across every file of the model
 * @param total    bytes of the whole model
 */
public record ModelDownload(String modelId, long received, long total, State state, String message) {

    /** {@code IDLE} with a message is a download the user cancelled. */
    public enum State { IDLE, RUNNING, VERIFYING, DONE, FAILED }

    public int percent() {
        return total <= 0 ? 0 : (int) Math.min(100, received * 100 / total);
    }

    public static ModelDownload idle() {
        return new ModelDownload("", 0, 0, State.IDLE, "");
    }
}
