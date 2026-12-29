package com.snowdesk.app;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/**
 * Detects a quick double-press of the hardware volume buttons (Up or Down).
 * Deduplicates rapid duplicate events (e.g. from both key event + VOLUME_CHANGED_ACTION
 * or multiple audio stream notifications for one physical press).
 */
public final class VolumeDoublePressDetector {
    private static final long MIN_INTERVAL_MS = 95L;   // debounce single press duplicates
    private static final long MAX_INTERVAL_MS = 550L;  // max gap for double press

    private static long lastPressMs = 0L;

    private VolumeDoublePressDetector() {}

    public static synchronized boolean onVolumePress(Context context) {
        long now = SystemClock.uptimeMillis();
        long delta = now - lastPressMs;

        if (lastPressMs > 0L && delta < MIN_INTERVAL_MS) {
            // Duplicate notification for the same physical press
            return false;
        }

        if (lastPressMs > 0L && delta <= MAX_INTERVAL_MS) {
            lastPressMs = 0L;
            if (SnowOverlayService.isRunning()) {
                Intent i = new Intent(context, SnowOverlayService.class);
                i.setAction(SnowOverlayService.ACTION_TOGGLE_HIDE);
                context.startService(i);
            }
            return true;
        }

        lastPressMs = now;
        return false;
    }

    public static synchronized void reset() {
        lastPressMs = 0L;
    }
}
