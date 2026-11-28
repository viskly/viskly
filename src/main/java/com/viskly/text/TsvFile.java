// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.text;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The lines of one hand-editable text file under {@code ~/.viskly}, shared by the
 * dictionary and the snippets.
 *
 * <p>Kept as raw lines rather than parsed entries so that adding or removing one entry
 * from the settings window leaves everything else in the file exactly as its owner wrote
 * it: comments, blank lines, and the lines we could not make sense of.
 *
 * <p>Not thread-safe; the owner synchronises.
 */
final class TsvFile {

    private static final Logger log = LoggerFactory.getLogger(TsvFile.class);

    /** What the file looked like when it was last read; a missing file is (-1, -1). */
    private record Stamp(long modified, long size) {
        static final Stamp MISSING = new Stamp(-1, -1);
    }

    private final Path file;
    private final List<String> header;
    private List<String> lines = List.of();
    private Stamp seen;
    /**
     * The file on disk is not UTF-8, so {@link #lines} holds replacement characters where
     * its letters were. Writing them back would be the end of those letters; see
     * {@link #write}.
     */
    private boolean lossy;

    /**
     * @param header comment lines put at the top when the file is first created, so that
     *               whoever opens it in an editor finds the format explained there
     */
    TsvFile(Path file, String... header) {
        this.file = file;
        this.header = List.of(header);
    }

    Path path() {
        return file;
    }

    List<String> lines() {
        return lines;
    }

    /**
     * Reads the file again if it changed on disk. Called before every use, so an edit made
     * in a text editor applies to the next dictation without a restart, and a save from
     * the settings window never writes over an edit it has not seen. One stat per call.
     *
     * @return true when {@link #lines()} is new and whatever was derived from it is stale
     */
    boolean refresh() {
        Stamp now = stamp();
        if (now.equals(seen)) {
            return false;
        }
        // The stamp is taken before the read: a write landing in between is read now and
        // then once more next time, which is harmless; the other order could miss it.
        seen = now;
        lines = read();
        return true;
    }

    private Stamp stamp() {
        try {
            BasicFileAttributes attributes = Files.readAttributes(file, BasicFileAttributes.class);
            return new Stamp(attributes.lastModifiedTime().toMillis(), attributes.size());
        } catch (IOException e) {
            return Stamp.MISSING;
        }
    }

    private List<String> read() {
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            byte[] bytes = Files.readAllBytes(file);
            String text;
            try {
                text = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(bytes)).toString();
                lossy = false;
            } catch (CharacterCodingException e) {
                // Saved in another encoding by some editor, Windows-1250 as likely as
                // any. Which one cannot be told from the bytes, so none is guessed: the
                // file is read as UTF-8 all the same and loses the odd letter here, not
                // every entry in it. What it must not lose is those letters on disk.
                text = new String(bytes, StandardCharsets.UTF_8);
                if (!lossy) {
                    log.warn("{} is not UTF-8: some letters in it cannot be read. Save it as UTF-8 "
                            + "in your editor; until then it is copied aside before Viskly changes it", file);
                }
                lossy = true;
            }
            if (text.startsWith("﻿")) {
                text = text.substring(1); // a byte order mark would glue itself to the first entry
            }
            return text.lines().toList();
        } catch (IOException e) {
            log.warn("Could not read {}, carrying on without it", file, e);
            return List.of();
        }
    }

    /**
     * Replaces the file's content. On failure the file and {@link #lines()} both stay as
     * they were, so the settings window keeps showing what is really on disk.
     */
    boolean write(List<String> next) {
        List<String> content = new ArrayList<>();
        if (lines.isEmpty()) {
            content.addAll(header);
        }
        content.addAll(next);
        try {
            Files.createDirectories(file.getParent());
            if (lossy) {
                // The lines about to be written carry replacement characters where the
                // file has letters this could not read. The first save from the settings
                // window used to put those over the original for good.
                keepOriginal();
            }
            // Written beside the real file and moved over it, as Settings.save() does: a
            // crash mid-write leaves the previous file, not half of the new one.
            Path beside = file.resolveSibling(file.getFileName() + ".new");
            Files.write(beside, content, StandardCharsets.UTF_8);
            Files.move(beside, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.error("Could not write {}", file, e);
            return false;
        }
        lines = List.copyOf(content);
        seen = stamp();
        lossy = false; // what is on disk now is what was just written, in UTF-8
        return true;
    }

    /**
     * Copies the file as it is to {@code <name>.bak} before it is replaced, or to
     * {@code .bak2}, {@code .bak3} when that name is taken: an earlier backup is somebody's
     * original too. Throws when the copy cannot be made, and the write is then given up,
     * since the bytes on disk are the only ones there are.
     */
    private void keepOriginal() throws IOException {
        if (!Files.isRegularFile(file)) {
            return;
        }
        Path backup = file.resolveSibling(file.getFileName() + ".bak");
        for (int n = 2; Files.exists(backup); n++) {
            backup = file.resolveSibling(file.getFileName() + ".bak" + n);
        }
        Files.copy(file, backup, StandardCopyOption.COPY_ATTRIBUTES);
        log.warn("{} was not UTF-8. It has been kept unchanged as {} before being rewritten", file, backup);
    }
}
