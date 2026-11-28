// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.model;

/**
 * One file of a downloadable model.
 *
 * @param name   the name it has on disk, which is also what the runtime looks for
 * @param url    pinned to a revision, never to a branch: a new upload under the same name
 *               would otherwise fail the checksum on every fresh install
 * @param sha256 of the whole file, lower-case hex; what decides that a download succeeded
 * @param bytes  the exact size, for progress and for telling "incomplete" from "wrong"
 */
public record ModelFile(String name, String url, String sha256, long bytes) {
}
