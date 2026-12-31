package io.github.c17hometoolkit;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Pure-Java sliding-window circuit breaker for gesture bridges (no Android dependency).
 *
 * <p>Window convention (half-open interval): a crash recorded at {@code t} is counted at query
 * time {@code now} iff {@code now - t < windowMs} (i.e. {@code t > now - windowMs}). Therefore an
 * entry whose age is exactly {@code windowMs} (60,000 ms in default 60s window) has slid out,
 * while one with age {@code windowMs - 1} (59,999 ms) is still inside.
 *
 * <p>Once tripped, the breaker latches ({@code isTripped()} stays true and
 * {@code shouldAllowHook()} stays false) even after old crashes age out, until {@link #reset()}
 * is called explicitly (or M1's persisted store restores a tripped state). Never throws on clock
 * skew: backwards {@code nowMs} jumps are clamped to the greatest time already observed.
 */
final class GestureCircuitBreakerPolicy {
    static final long DEFAULT_WINDOW_MS = 60_000L;
    static final int DEFAULT_TRIP_THRESHOLD = 4;

    private final long windowMs;
    private final int tripThreshold;
    private final Deque<Long> crashTimes = new ArrayDeque<>();

    private boolean tripped;
    private long lastTripTimeMs = -1L;
    private long lastNowMs = Long.MIN_VALUE;
    private boolean hasSeenTime;

    GestureCircuitBreakerPolicy() {
        this(DEFAULT_WINDOW_MS, DEFAULT_TRIP_THRESHOLD);
    }

    GestureCircuitBreakerPolicy(long windowMs, int tripThreshold) {
        if (windowMs <= 0L) {
            throw new IllegalArgumentException("windowMs must be > 0: " + windowMs);
        }
        if (tripThreshold < 1) {
            throw new IllegalArgumentException("tripThreshold must be >= 1: " + tripThreshold);
        }
        this.windowMs = windowMs;
        this.tripThreshold = tripThreshold;
    }

    /** Records one bridge/launcher gesture crash; returns {@code true} if breaker is open. */
    synchronized boolean recordCrash(long nowMs) {
        long now = advanceNow(nowMs);
        pruneLocked(now);
        crashTimes.addLast(now);
        if (!tripped && crashTimes.size() >= tripThreshold) {
            tripped = true;
            lastTripTimeMs = now;
        }
        return tripped;
    }

    /** True when new gesture bridge injections are allowed (inverse of latched trip state). */
    synchronized boolean shouldAllowHook() {
        return !tripped;
    }

    synchronized boolean isTripped() {
        return tripped;
    }

    /** Number of crash records currently inside the half-open window at {@code nowMs}. */
    synchronized int crashCountInWindow(long nowMs) {
        pruneLocked(advanceNow(nowMs));
        return crashTimes.size();
    }

    synchronized long lastTripTimeMs() {
        return lastTripTimeMs;
    }

    synchronized long windowMs() {
        return windowMs;
    }

    synchronized int tripThreshold() {
        return tripThreshold;
    }

    /** Manual reset (used by settings diagnostics / M1 store clear); restores hook permission. */
    synchronized void reset() {
        crashTimes.clear();
        tripped = false;
        lastTripTimeMs = -1L;
        lastNowMs = Long.MIN_VALUE;
        hasSeenTime = false;
    }

    private void pruneLocked(long now) {
        while (!crashTimes.isEmpty()) {
            Long head = crashTimes.peekFirst();
            if (head != null && now - head.longValue() >= windowMs) {
                crashTimes.pollFirst();
            } else {
                break;
            }
        }
    }

    private long advanceNow(long nowMs) {
        if (!hasSeenTime || nowMs >= lastNowMs) {
            lastNowMs = nowMs;
            hasSeenTime = true;
        }
        return lastNowMs;
    }
}
