// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.model;

import java.nio.file.Path;

/**
 * A model that is on disk, which is everything an engine needs to load it.
 *
 * @param id           the catalogue id, or empty for a file the user chose themselves
 * @param name         the catalogue name, or the file name of a chosen file
 * @param location     the file for a single-file model, the folder for one of several
 * @param bytes        what it occupies on disk
 * @param ramMegabytes roughly what loading it costs; an estimate for a chosen file
 */
public record InstalledModel(String id, String name, ModelSpec.Family family, Path location,
                             long bytes, int ramMegabytes) {

    /** Chosen from disk rather than downloaded: no checksum is known for it. */
    public boolean custom() {
        return id.isEmpty();
    }

    public ModelSpec.Runtime runtime() {
        return family.runtime();
    }
}
