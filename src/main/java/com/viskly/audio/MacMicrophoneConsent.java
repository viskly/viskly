// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.audio;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The microphone consent, read from AVFoundation without asking for it.
 *
 * <p>Java Sound cannot tell: without the consent the line opens, starts and delivers
 * zeros, and nothing throws. {@code +[AVCaptureDevice authorizationStatusForMediaType:]}
 * answers the question itself. Only that selector is used and never
 * {@code requestAccessForMediaType:}, so reading the status cannot put up a prompt.
 * Measured on macOS 27 with JDK 25: about 18 ms for the first call, which loads
 * AVFoundation, and about 7 ms afterwards. That is too slow for a paint loop and fine for
 * a pane that is opened by hand, off the event dispatch thread.
 *
 * <p>Everything is bound on first use, so a failed lookup costs the answer and not the
 * application.
 */
final class MacMicrophoneConsent implements Supplier<MicrophoneConsent> {

    private static final Logger log = LoggerFactory.getLogger(MacMicrophoneConsent.class);

    private static final String OBJC = "/usr/lib/libobjc.A.dylib";
    private static final String AVFOUNDATION =
            "/System/Library/Frameworks/AVFoundation.framework/AVFoundation";

    // ofAuto, as everywhere else in the FFM bindings: the class, the selector and the
    // media type are process-wide and nothing here is ever freed.
    private final Arena arena = Arena.ofAuto();

    private MethodHandle statusFor;
    private MemorySegment deviceClass;
    private MemorySegment selector;
    private MemorySegment audio;
    private boolean bound;
    private boolean broken;

    @Override
    public synchronized MicrophoneConsent get() {
        if (broken) {
            return MicrophoneConsent.UNKNOWN;
        }
        try {
            if (!bound) {
                bind();
            }
            long raw = (long) statusFor.invokeExact(deviceClass, selector, audio);
            return switch ((int) raw) {
                case 0 -> MicrophoneConsent.NOT_DETERMINED;
                case 1 -> MicrophoneConsent.RESTRICTED;
                case 2 -> MicrophoneConsent.DENIED;
                case 3 -> MicrophoneConsent.AUTHORIZED;
                default -> MicrophoneConsent.UNKNOWN;
            };
        } catch (Throwable t) {
            // Once is enough: the answer will not get better, and the pane asks often.
            broken = true;
            log.warn("Could not read the microphone consent", t);
            return MicrophoneConsent.UNKNOWN;
        }
    }

    private void bind() throws Throwable {
        Linker linker = Linker.nativeLinker();
        SymbolLookup objc = SymbolLookup.libraryLookup(OBJC, arena);
        SymbolLookup av = SymbolLookup.libraryLookup(AVFOUNDATION, arena);

        MethodHandle getClass = linker.downcallHandle(objc.findOrThrow("objc_getClass"),
                FunctionDescriptor.of(ADDRESS, ADDRESS));
        MethodHandle registerName = linker.downcallHandle(objc.findOrThrow("sel_registerName"),
                FunctionDescriptor.of(ADDRESS, ADDRESS));
        // NSInteger (id, SEL, id): objc_msgSend is not variadic in the ABI, so the handle
        // carries exactly the types of the method it lands in.
        statusFor = linker.downcallHandle(objc.findOrThrow("objc_msgSend"),
                FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, ADDRESS));

        deviceClass = (MemorySegment) getClass.invokeExact(arena.allocateFrom("AVCaptureDevice"));
        if (deviceClass.equals(MemorySegment.NULL)) {
            // Messaging nil returns 0, which would read as NOT_DETERMINED.
            throw new IllegalStateException("AVCaptureDevice is not available");
        }
        selector = (MemorySegment) registerName.invokeExact(
                arena.allocateFrom("authorizationStatusForMediaType:"));
        // A global of type NSString *: the symbol is the cell, the string is what it holds.
        audio = av.findOrThrow("AVMediaTypeAudio").reinterpret(ADDRESS.byteSize()).get(ADDRESS, 0);
        bound = true;
    }
}
