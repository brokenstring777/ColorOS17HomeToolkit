package io.github.c17hometoolkit;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Persistent crash-history store for the M1 gesture enhancement circuit breaker.
 *
 * <p>Lives in the com.android.launcher private files directory. Writes are atomic via a
 * {@code .tmp} file + fsync + rename/move so a crash mid-write can never corrupt the latch state.
 * Delegates sliding-window counting to {@link GestureCircuitBreakerPolicy} (60s half-open window,
 * threshold 4) and additionally persists the latched trip flag so the trip survives launcher
 * process restarts even after individual crash timestamps age out of the 60s window.
 *
 * <p>Pure Java (java.io / java.nio.file only) so it can run in host JVM unit tests. File format:
 * line 1 = {@code v1 <tripped 0|1> <lastTripEpochMs>}; line 2 = space-separated epoch ms timestamps.
 * Line 1 always carries the literal {@code v1} format-version prefix on persist, and load requires it.
 *
 * <p>Optional {@link ErrorListener} receives throttled (10s per operation) load/persist failure
 * callbacks so I/O or parse exceptions are never silently swallowed, while load/persist still never
 * throw into the gesture pipeline. Zero Android dependencies.
 */
final class GestureCircuitBreakerStore {
    static final String STORE_FILE_NAME = "c17_gesture_enhance_breaker.txt";
    private static final String FILE_VERSION = "v1";
    private static final long ERROR_LOG_THROTTLE_MS = 10_000L;

    interface ErrorListener {
        void onStoreError(String op, String summary, Throwable error);
    }

    private final File stateFile;
    private final File tmpFile;
    private final ErrorListener errorListener;
    private final java.util.function.LongSupplier clockMs;
    private long lastLoadErrorNotifyMs = Long.MIN_VALUE;
    private long lastPersistErrorNotifyMs = Long.MIN_VALUE;
    private volatile String lastErrorSummary;
    private volatile int loadErrorCount;
    private volatile int persistErrorCount;

    GestureCircuitBreakerStore(File stateFile) {
        this(stateFile, null);
    }

    GestureCircuitBreakerStore(File stateFile, ErrorListener errorListener) {
        this(stateFile, errorListener, new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() { return System.currentTimeMillis(); }
        });
    }

    GestureCircuitBreakerStore(File stateFile, ErrorListener errorListener,
                               java.util.function.LongSupplier clockMs) {
        if (stateFile == null) throw new IllegalArgumentException("stateFile must not be null");
        this.stateFile = stateFile;
        this.tmpFile = new File(stateFile.getPath() + ".tmp");
        this.errorListener = errorListener;
        this.clockMs = clockMs != null ? clockMs : new java.util.function.LongSupplier() {
            @Override
            public long getAsLong() { return System.currentTimeMillis(); }
        };
    }

    File file() { return stateFile; }
    String lastErrorSummary() { return lastErrorSummary; }
    int loadErrorCount() { return loadErrorCount; }
    int persistErrorCount() { return persistErrorCount; }

    private synchronized void notifyStoreError(String op, Throwable t) {
        String cls = t == null ? "Unknown" : t.getClass().getName();
        String msg = (t == null || t.getMessage() == null) ? "" : (": " + t.getMessage());
        lastErrorSummary = op + " " + cls + msg;
        long now = clockMs.getAsLong();
        if ("load".equals(op)) {
            loadErrorCount++;
            if (lastLoadErrorNotifyMs != Long.MIN_VALUE
                    && now - lastLoadErrorNotifyMs >= 0L && now - lastLoadErrorNotifyMs < ERROR_LOG_THROTTLE_MS) {
                return;
            }
            lastLoadErrorNotifyMs = now;
        } else if ("persist".equals(op)) {
            persistErrorCount++;
            if (lastPersistErrorNotifyMs != Long.MIN_VALUE
                    && now - lastPersistErrorNotifyMs >= 0L && now - lastPersistErrorNotifyMs < ERROR_LOG_THROTTLE_MS) {
                return;
            }
            lastPersistErrorNotifyMs = now;
        }
        if (errorListener != null) {
            try {
                errorListener.onStoreError(op, lastErrorSummary, t);
            } catch (Throwable ignored) {
                // Listener must never break store safety.
            }
        }
    }

    static final class Snapshot {
        final boolean tripped;
        final long lastTripMs;
        final List<Long> crashTimes;

        Snapshot(boolean tripped, long lastTripMs, List<Long> crashTimes) {
            this.tripped = tripped;
            this.lastTripMs = lastTripMs;
            this.crashTimes = Collections.unmodifiableList(new ArrayList<>(crashTimes));
        }
    }

    synchronized Snapshot snapshot() {
        return load();
    }

    /** True when enhancement hooks must be disabled (latched trip or >=4 crashes in 60s). */
    synchronized boolean isTripped(long nowMs) {
        Snapshot s = load();
        GestureCircuitBreakerPolicy p = replayPolicy(s.crashTimes, nowMs);
        return s.tripped || p.isTripped();
    }

    /** Inverse of isTripped: used to gate only M1 enhancements, never the base home bridge. */
    synchronized boolean shouldAllowEnhanced(long nowMs) {
        return !isTripped(nowMs);
    }

    synchronized int crashCountInWindow(long nowMs) {
        Snapshot s = load();
        return replayPolicy(s.crashTimes, nowMs).crashCountInWindow(nowMs);
    }

    /**
     * Records one crash timestamp (epoch ms), prunes timestamps outside the 60s window and
     * atomically persists state. Returns true when the breaker is now tripped/latched.
     */
    synchronized boolean recordCrash(long nowMs) {
        Snapshot prev = load();
        List<Long> times = new ArrayList<>();
        for (Long t : prev.crashTimes) {
            if (t != null && nowMs - t >= 0L && nowMs - t < GestureCircuitBreakerPolicy.DEFAULT_WINDOW_MS) {
                times.add(t);
            }
        }
        times.add(nowMs);
        Collections.sort(times);
        GestureCircuitBreakerPolicy p = new GestureCircuitBreakerPolicy();
        for (Long t : times) p.recordCrash(t);
        boolean tripped = prev.tripped || p.isTripped();
        long lastTrip = prev.tripped ? prev.lastTripMs : p.lastTripTimeMs();
        persist(new Snapshot(tripped, lastTrip, times));
        return tripped;
    }

    /** Clears both persisted crash timestamps and the latched trip flag (and removes .tmp). */
    synchronized void clear() {
        if (tmpFile.exists()) tmpFile.delete();
        if (stateFile.exists()) stateFile.delete();
    }

    private GestureCircuitBreakerPolicy replayPolicy(List<Long> crashTimes, long nowMs) {
        GestureCircuitBreakerPolicy p = new GestureCircuitBreakerPolicy();
        List<Long> sorted = new ArrayList<>(crashTimes);
        Collections.sort(sorted);
        for (Long t : sorted) {
            if (t != null && t <= nowMs + GestureCircuitBreakerPolicy.DEFAULT_WINDOW_MS) {
                p.recordCrash(t);
            }
        }
        return p;
    }

    private Snapshot load() {
        boolean tripped = false;
        long lastTrip = 0L;
        List<Long> times = new ArrayList<>();
        if (!stateFile.isFile()) return new Snapshot(false, 0L, times);
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(stateFile), StandardCharsets.UTF_8));
            String l1 = reader.readLine();
            String l2 = reader.readLine();
            if (l1 != null) {
                String[] p1 = l1.trim().split("\\s+");
                if (p1.length >= 3 && FILE_VERSION.equals(p1[0])) {
                    tripped = "1".equals(p1[1]);
                    try { lastTrip = Long.parseLong(p1[2]); } catch (NumberFormatException ignored) {}
                }
            }
            if (l2 != null && !l2.trim().isEmpty()) {
                for (String tok : l2.trim().split("\\s+")) {
                    try {
                        long v = Long.parseLong(tok);
                        if (v > 0L) times.add(v);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            // Corrupt/unreadable store must never block the base bridge; treat as empty state, but report.
            notifyStoreError("load", t);
            return new Snapshot(false, 0L, new ArrayList<Long>());
        } finally {
            if (reader != null) {
                try { reader.close(); } catch (Throwable ignored) {}
            }
        }
        Collections.sort(times);
        return new Snapshot(tripped, lastTrip, times);
    }

    private void persist(Snapshot s) {
        PrintWriter w = null;
        FileOutputStream fos = null;
        try {
            File parent = stateFile.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            if (tmpFile.exists()) tmpFile.delete();
            fos = new FileOutputStream(tmpFile);
            OutputStreamWriter osw = new OutputStreamWriter(fos, StandardCharsets.UTF_8);
            w = new PrintWriter(osw);
            w.println(FILE_VERSION + " " + (s.tripped ? "1" : "0") + " " + s.lastTripMs);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < s.crashTimes.size(); i++) {
                if (i > 0) sb.append(' ');
                sb.append(s.crashTimes.get(i).longValue());
            }
            w.println(sb.toString());
            w.flush();
            fos.getFD().sync();
            w.close();
            w = null;
            fos.close();
            fos = null;
            try {
                Files.move(tmpFile.toPath(), stateFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable atomicFail) {
                try {
                    Files.move(tmpFile.toPath(), stateFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } catch (Throwable moveFail) {
                    if (stateFile.exists()) stateFile.delete();
                    if (!tmpFile.renameTo(stateFile)) throw new IllegalStateException("atomic store rename failed");
                }
            }
        } catch (Throwable t) {
            // Never throw out of breaker persistence into the gesture pipeline, but report via callback.
            notifyStoreError("persist", t);
        } finally {
            if (w != null) w.close();
            if (fos != null) {
                try { fos.close(); } catch (Throwable ignored) {}
            }
            if (tmpFile.exists()) {
                try { tmpFile.delete(); } catch (Throwable ignored) {}
            }
        }
    }
}
