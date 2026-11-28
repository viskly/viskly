// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The catalogue is data, and a typo in it shows up only as a download that fails on
 * someone else's machine. These hold every entry to the rules the downloader relies on.
 */
class ModelCatalogTest {

    @Test
    void idsAreUniqueAndSafeAsFolderNames() {
        Set<String> ids = new HashSet<>();
        for (ModelSpec spec : ModelCatalog.all()) {
            assertThat(ids.add(spec.id())).as("id %s is used once", spec.id()).isTrue();
            assertThat(spec.id()).matches("[a-z0-9][a-z0-9._-]*");
        }
    }

    @Test
    void everyFileIsFetchedOverHttpsFromAPinnedRevision() {
        for (ModelSpec spec : ModelCatalog.all()) {
            assertThat(spec.files()).as("files of %s", spec.id()).isNotEmpty();
            Set<String> names = new HashSet<>();
            for (ModelFile file : spec.files()) {
                String what = spec.id() + "/" + file.name();
                // A 40-digit commit, not "main": a branch can be given a new file under
                // the same name, and the checksum would then fail for every new install.
                assertThat(file.url()).as(what)
                        .matches("https://huggingface\\.co/[\\w.-]+/[\\w.-]+/resolve/[0-9a-f]{40}/.+")
                        .endsWith("/" + file.name());
                assertThat(file.sha256()).as(what).matches("[0-9a-f]{64}");
                assertThat(file.bytes()).as(what).isPositive();
                assertThat(file.name()).as(what).doesNotContain("/").doesNotContain("..");
                assertThat(names.add(file.name())).as("%s appears once", what).isTrue();
            }
        }
    }

    @Test
    void everyEntrySaysWhatAPersonNeedsToChoose() {
        for (ModelSpec spec : ModelCatalog.all()) {
            assertThat(spec.name()).as(spec.id()).isNotBlank();
            assertThat(spec.languages()).as(spec.id()).isNotBlank();
            assertThat(spec.goodFor()).as(spec.id()).isNotBlank().doesNotContain("\u2014");
            assertThat(spec.licence()).as(spec.id()).isNotBlank();
            assertThat(spec.ramMegabytes()).as(spec.id()).isPositive();
            assertThat(spec.downloadBytes()).as(spec.id()).isPositive();
        }
    }

    @Test
    void whisperModelsAreOneFileAndTheOthersAFolder() {
        for (ModelSpec spec : ModelCatalog.all()) {
            if (spec.runtime() == ModelSpec.Runtime.WHISPER_CPP) {
                assertThat(spec.files()).as(spec.id()).hasSize(1);
                assertThat(spec.files().getFirst().name()).startsWith("ggml-").endsWith(".bin");
            } else {
                assertThat(spec.files()).as(spec.id()).hasSizeGreaterThan(1)
                        .anyMatch(file -> file.name().equals("tokens.txt"));
            }
        }
    }

    @Test
    void theDefaultIsStillTheFileEveryExistingInstallHas() {
        ModelSpec spec = ModelCatalog.find(ModelCatalog.DEFAULT_ID).orElseThrow();
        ModelFile file = spec.files().getFirst();
        assertThat(file.name()).isEqualTo(ModelStore.FILE);
        assertThat(file.url()).isEqualTo("https://huggingface.co/ggerganov/whisper.cpp/resolve/"
                + "98aa99a0a9db05ae2342309f5096248665f7cba3/ggml-large-v3-turbo-q5_0.bin");
        assertThat(file.sha256()).isEqualTo("394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2");
        assertThat(file.bytes()).isEqualTo(574_041_195L);
    }
}
