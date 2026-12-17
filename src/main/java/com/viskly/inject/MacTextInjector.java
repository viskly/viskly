// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.inject;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BOOLEAN;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.awt.Toolkit;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.function.IntSupplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Inserting text on macOS: the clipboard plus a synthetic <kbd>⌘V</kbd>.
 *
 * <p>Why not "type" it character by character: on longer text you can watch it being
 * spelled out, Polish diacritics would need mapping onto the keyboard layout, and every
 * character is a separate system event. The clipboard inserts the whole thing at once.
 *
 * <p>The price is that we tread on the user's clipboard — hence we remember what was
 * there and put it back after pasting. Remembering only works for text, though: images
 * and files from someone else's clipboard cannot be reproduced faithfully once we have
 * taken ownership. When the clipboard held something other than text we say so in the
 * log rather than pretend nothing happened.
 *
 * <p>Requires Accessibility consent — without it {@code CGEventPost} silently does
 * nothing. There is no error code for that, hence the check before the first paste.
 */
public final class MacTextInjector implements TextInjector {

    private static final Logger log = LoggerFactory.getLogger(MacTextInjector.class);

    private static final String APPLICATION_SERVICES =
            "/System/Library/Frameworks/ApplicationServices.framework/ApplicationServices";
    private static final String CORE_FOUNDATION =
            "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation";

    /** kVK_ANSI_V — the V key code, independent of keyboard layout. */
    private static final short KEY_V = 9;
    /** kCGEventFlagMaskCommand */
    private static final long FLAG_COMMAND = 0x00100000L;
    /** kCGHIDEventTap — injected at the system level, not into one application. */
    private static final int HID_EVENT_TAP = 0;

    private final Arena arena = Arena.ofAuto();
    private final MethodHandle createKeyboardEvent;
    private final MethodHandle setFlags;
    private final MethodHandle post;
    private final MethodHandle release;
    private final MethodHandle isProcessTrusted;
    private final MethodHandle isProcessTrustedWithOptions;
    private final MethodHandle dictionaryCreate;
    private final MemorySegment promptOption;
    private final MemorySegment booleanTrue;
    private final MemorySegment keyCallbacks;
    private final MemorySegment valueCallbacks;

    /** Null if AppKit could not be reached, in which case AWT carries the text alone. */
    private final MacPasteboard pasteboard = openPasteboard();
    private final int settleMillis;
    /** Created on the first paste, when the clipboard is first reached. */
    private ClipboardRestore restore;
    /** Read on every paste: the settings window changes it while the application runs. */
    private final IntSupplier restoreDelayMillis;

    public MacTextInjector(int settleMillis, IntSupplier restoreDelayMillis) {
        this.settleMillis = settleMillis;
        this.restoreDelayMillis = restoreDelayMillis;

        Linker linker = Linker.nativeLinker();
        SymbolLookup services = SymbolLookup.libraryLookup(APPLICATION_SERVICES, arena);
        SymbolLookup foundation = SymbolLookup.libraryLookup(CORE_FOUNDATION, arena);

        this.createKeyboardEvent = linker.downcallHandle(
                services.findOrThrow("CGEventCreateKeyboardEvent"),
                FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_SHORT, JAVA_BOOLEAN));
        this.setFlags = linker.downcallHandle(
                services.findOrThrow("CGEventSetFlags"),
                FunctionDescriptor.ofVoid(ADDRESS, JAVA_LONG));
        this.post = linker.downcallHandle(
                services.findOrThrow("CGEventPost"),
                FunctionDescriptor.ofVoid(JAVA_INT, ADDRESS));
        this.release = linker.downcallHandle(
                foundation.findOrThrow("CFRelease"),
                FunctionDescriptor.ofVoid(ADDRESS));
        this.isProcessTrusted = linker.downcallHandle(
                services.findOrThrow("AXIsProcessTrusted"),
                FunctionDescriptor.of(JAVA_BOOLEAN));
        this.isProcessTrustedWithOptions = linker.downcallHandle(
                services.findOrThrow("AXIsProcessTrustedWithOptions"),
                FunctionDescriptor.of(JAVA_BOOLEAN, ADDRESS));
        this.dictionaryCreate = linker.downcallHandle(
                foundation.findOrThrow("CFDictionaryCreate"),
                FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS));
        // Globals of pointer type: the symbol is the cell, so it is read once more. The two
        // callback tables are structs, passed by the symbol's own address.
        this.promptOption = services.findOrThrow("kAXTrustedCheckOptionPrompt")
                .reinterpret(ADDRESS.byteSize()).get(ADDRESS, 0);
        this.booleanTrue = foundation.findOrThrow("kCFBooleanTrue")
                .reinterpret(ADDRESS.byteSize()).get(ADDRESS, 0);
        this.keyCallbacks = foundation.findOrThrow("kCFTypeDictionaryKeyCallBacks");
        this.valueCallbacks = foundation.findOrThrow("kCFTypeDictionaryValueCallBacks");
    }

    @Override
    public Result insert(String text) {
        Clipboard clipboard = systemClipboard();
        if (clipboard == null) {
            return Result.FAILED;
        }

        String previous = readText(clipboard);
        if (!put(clipboard, text)) {
            return Result.FAILED;
        }
        ClipboardRestore.Mark mark = restoreFor(clipboard).mark(text);

        // On both CLIPBOARD_ONLY paths below the previous content is deliberately not put
        // back. The user has just been told to paste the text themselves, and restoring
        // the old clipboard a moment later made that Cmd+V paste something else entirely.
        if (!trusted()) {
            log.warn("""
                    The text is in the clipboard, but I cannot paste it: no Accessibility
                    consent. Settings > Privacy & Security > Accessibility: tick the
                    application you launch the JVM from, quit it with Cmd+Q and start it
                    again. For now, paste it yourself (Cmd+V).""");
            return Result.CLIPBOARD_ONLY;
        }

        // A moment for the clipboard to settle — without it you occasionally get the
        // previous contents pasted, especially when the target app reads it lazily.
        sleep(settleMillis);

        try {
            pressCommandV();
        } catch (Throwable t) {
            log.error("CGEventPost failed, the text stays in the clipboard", t);
            return Result.CLIPBOARD_ONLY;
        }

        restoreFor(clipboard).later(mark, previous);
        return Result.PASTED;
    }

    @Override
    public Result copy(String text) {
        Clipboard clipboard = systemClipboard();
        return clipboard != null && put(clipboard, text) ? Result.CLIPBOARD_ONLY : Result.FAILED;
    }

    private Clipboard systemClipboard() {
        try {
            return Toolkit.getDefaultToolkit().getSystemClipboard();
        } catch (RuntimeException | Error e) {
            log.error("No clipboard access; is the application starting in headless mode?", e);
            return null;
        }
    }

    /** Through NSPasteboard as transient content (see MacPasteboard), AWT only as a fallback. */
    private boolean put(Clipboard clipboard, String text) {
        return (pasteboard != null && pasteboard.writeTransient(text))
                || write(clipboard, new StringSelection(text));
    }

    private void pressCommandV() throws Throwable {
        MemorySegment keyDown = (MemorySegment) createKeyboardEvent
                .invokeExact(MemorySegment.NULL, KEY_V, true);
        setFlags.invokeExact(keyDown, FLAG_COMMAND);
        post.invokeExact(HID_EVENT_TAP, keyDown);
        release.invokeExact(keyDown);

        MemorySegment keyUp = (MemorySegment) createKeyboardEvent
                .invokeExact(MemorySegment.NULL, KEY_V, false);
        setFlags.invokeExact(keyUp, FLAG_COMMAND);
        post.invokeExact(HID_EVENT_TAP, keyUp);
        release.invokeExact(keyUp);
    }

    @Override
    public boolean canPaste() {
        return trusted();
    }

    @Override
    public void askToPaste() {
        if (trusted()) {
            return;
        }
        try (Arena call = Arena.ofConfined()) {
            MemorySegment keys = call.allocate(ADDRESS, 1);
            keys.set(ADDRESS, 0, promptOption);
            MemorySegment values = call.allocate(ADDRESS, 1);
            values.set(ADDRESS, 0, booleanTrue);
            MemorySegment options = (MemorySegment) dictionaryCreate.invokeExact(
                    MemorySegment.NULL, keys, values, 1L, keyCallbacks, valueCallbacks);
            boolean granted = (boolean) isProcessTrustedWithOptions.invokeExact(options);
            release.invokeExact(options);
            log.info("Asked for Accessibility, granted: {}", granted);
        } catch (Throwable t) {
            log.warn("Could not ask for Accessibility", t);
        }
    }

    private boolean trusted() {
        try {
            return (boolean) isProcessTrusted.invokeExact();
        } catch (Throwable t) {
            return false;
        }
    }

    private String readText(Clipboard clipboard) {
        try {
            if (clipboard.isDataFlavorAvailable(DataFlavor.stringFlavor)) {
                return (String) clipboard.getData(DataFlavor.stringFlavor);
            }
            if (clipboard.getContents(null) != null) {
                log.debug("The clipboard held something other than text — that will not be restored");
            }
        } catch (Exception e) {
            log.debug("Could not read the clipboard", e);
        }
        return null;
    }

    private boolean write(Clipboard clipboard, StringSelection content) {
        // Another application can hold the clipboard for a moment — normal, not an error.
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                clipboard.setContents(content, null);
                return true;
            } catch (IllegalStateException e) {
                sleep(20);
            }
        }
        log.error("The clipboard stayed locked by another application");
        return false;
    }

    /**
     * The target application reads the clipboard asynchronously, so the restore waits for
     * the configured delay and then only goes ahead if the transcript is still there; see
     * {@link ClipboardRestore}.
     */
    private synchronized ClipboardRestore restoreFor(Clipboard clipboard) {
        if (restore == null) {
            restore = new ClipboardRestore(new ClipboardRestore.Board() {
                @Override
                public long changeCount() {
                    return pasteboard != null ? pasteboard.changeCount() : -1;
                }

                @Override
                public String text() {
                    return readText(clipboard);
                }

                @Override
                public boolean write(String text) {
                    return MacTextInjector.this.write(clipboard, new StringSelection(text));
                }
            }, restoreDelayMillis, MacTextInjector::sleep);
        }
        return restore;
    }

    private static MacPasteboard openPasteboard() {
        try {
            return new MacPasteboard();
        } catch (RuntimeException | LinkageError e) {
            log.warn("NSPasteboard unavailable, transcripts go through AWT's clipboard", e);
            return null;
        }
    }

    private static void sleep(int millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
