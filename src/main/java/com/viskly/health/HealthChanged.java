// Copyright (C) 2026 Karol Krawczyk
// SPDX-License-Identifier: GPL-3.0-only

package com.viskly.health;

/**
 * What {@link Health} found differs from what it found last time. Published on its own
 * thread, never on the event thread or AppKit's; the first one comes when the application
 * is ready.
 */
public record HealthChanged(HealthSnapshot health) {
}
