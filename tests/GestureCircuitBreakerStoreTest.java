package io.github.c17hometoolkit;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

public final class GestureCircuitBreakerStoreTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("c17_breaker_test").toFile();
        try {
            // 1. Sliding window: 3 crashes within 60s do not trip; 4th trips and persists across new instance.
            File f1 = new File(dir, "store1/" + GestureCircuitBreakerStore.STORE_FILE_NAME);
            GestureCircuitBreakerStore s1 = new GestureCircuitBreakerStore(f1);
            long t0 = 1_000_000L;
            check(!s1.recordCrash(t0), "crash 1 not tripped");
            check(!s1.recordCrash(t0 + 10_000L), "crash 2 not tripped");
            check(!s1.recordCrash(t0 + 20_000L), "crash 3 not tripped");
            check(s1.shouldAllowEnhanced(t0 + 20_000L), "still allows enhanced before 4th crash");
            check(s1.recordCrash(t0 + 30_000L), "crash 4 within 60s trips");
            check(s1.isTripped(t0 + 31_000L) && !s1.shouldAllowEnhanced(t0 + 31_000L), "isTripped true");
            check(f1.isFile(), "store file exists");
            File tmp = new File(f1.getPath() + ".tmp");
            check(!tmp.exists(), "atomic rename leaves no .tmp file behind");

            // Fresh instance (simulates launcher process restart) reads persisted latch and timestamps.
            GestureCircuitBreakerStore reloaded = new GestureCircuitBreakerStore(f1);
            check(reloaded.isTripped(t0 + 35_000L), "new store instance sees persisted trip");
            GestureCircuitBreakerStore.Snapshot snap = reloaded.snapshot();
            check(snap.tripped && snap.crashTimes.size() == 4, "snapshot has 4 timestamps and tripped flag");
            check(snap.lastTripMs == t0 + 30_000L, "lastTripMs persisted correctly");

            // 2. Latched trip survives even after crash timestamps age past the 60s window (explicit reset required).
            long muchLater = t0 + 300_000L;
            check(reloaded.isTripped(muchLater), "latched trip stays active after timestamps leave window");
            reloaded.recordCrash(muchLater);
            check(reloaded.snapshot().crashTimes.size() == 1, "old timestamps pruned outside half-open 60s window");

            // 3. 4th crash OUTSIDE 60s window (non-latched) does NOT trip.
            File f2 = new File(dir, "store2/" + GestureCircuitBreakerStore.STORE_FILE_NAME);
            GestureCircuitBreakerStore spaced = new GestureCircuitBreakerStore(f2);
            check(!spaced.recordCrash(10_000L), "spaced 1");
            check(!spaced.recordCrash(80_000L), "spaced 2 (70s gap)");
            check(!spaced.recordCrash(150_000L), "spaced 3 (70s gap)");
            check(!spaced.recordCrash(220_000L), "spaced 4 (70s gap) still NOT tripped");
            check(spaced.shouldAllowEnhanced(220_000L), "4 crashes spaced >60s apart keep enhanced enabled");

            // Half-open window boundary: t and t+60000 are NOT in the same window (now - t < 60000).
            File f3 = new File(dir, "store3/" + GestureCircuitBreakerStore.STORE_FILE_NAME);
            GestureCircuitBreakerStore boundary = new GestureCircuitBreakerStore(f3);
            boundary.recordCrash(0L);
            boundary.recordCrash(1L);
            boundary.recordCrash(2L);
            check(!boundary.recordCrash(60_000L), "t=60000 excludes t=0 (half-open window, count=3)");

            // 4. clear() deletes both state and tmp files and resets latch immediately.
            check(f1.isFile() && reloaded.isTripped(muchLater + 1L), "pre-clear store tripped");
            reloaded.clear();
            check(!f1.exists() && !tmp.exists(), "clear removes state and tmp files");
            GestureCircuitBreakerStore afterClear = new GestureCircuitBreakerStore(f1);
            check(!afterClear.isTripped(System.currentTimeMillis()) && afterClear.shouldAllowEnhanced(System.currentTimeMillis()),
                    "after clear new instance is not tripped");

            // 5. Corrupted store content never throws and is treated safely.
            File f4 = new File(dir, "store4/" + GestureCircuitBreakerStore.STORE_FILE_NAME);
            File parent = f4.getParentFile();
            parent.mkdirs();
            Files.write(f4.toPath(), "garbage-not-header\nnot-numbers-xyz\n".getBytes(StandardCharsets.UTF_8));
            GestureCircuitBreakerStore corrupt = new GestureCircuitBreakerStore(f4);
            check(!corrupt.isTripped(12345L), "corrupt store degrades without throwing");

            // 6. Atomic write survives rapid overwrite cycles with consistent readable content.
            GestureCircuitBreakerStore rapid = new GestureCircuitBreakerStore(new File(dir, "rapid/" + GestureCircuitBreakerStore.STORE_FILE_NAME));
            for (int i = 0; i < 50; i++) {
                rapid.recordCrash(500_000L + i * 100L);
            }
            List<Long> rt = new GestureCircuitBreakerStore(rapid.file()).snapshot().crashTimes;
            check(rt.size() == 50 && new GestureCircuitBreakerStore(rapid.file()).isTripped(500_005_000L),
                    "50 rapid crashes within window all retained and store latched tripped");

            // 6b. Persisted line 1 carries explicit v1 prefix.
            List<String> rapidLines = Files.readAllLines(rapid.file().toPath(), StandardCharsets.UTF_8);
            check(!rapidLines.isEmpty() && rapidLines.get(0).startsWith("v1 "),
                    "persist line 1 starts with literal v1 prefix");

            // 7. load() Throwable path: ErrorListener callback is throttled (10s) and lastErrorSummary recorded,
            //    never throws and never blocks base bridge (falls back to non-tripped state).
            final long[] fakeClock = {1_000_000L};
            java.util.function.LongSupplier clock = new java.util.function.LongSupplier() {
                @Override public long getAsLong() { return fakeClock[0]; }
            };
            final List<String> loadEvents = new java.util.ArrayList<>();
            GestureCircuitBreakerStore.ErrorListener loadListener = new GestureCircuitBreakerStore.ErrorListener() {
                @Override public void onStoreError(String op, String summary, Throwable error) {
                    check("load".equals(op), "load error callback op tag");
                    check(error != null, "load error callback non-null throwable");
                    loadEvents.add(summary);
                }
            };
            File unreadable = new File(dir, "missing_subdir_xyz/broken_store.txt") {
                @Override public boolean isFile() { return true; }
            };
            GestureCircuitBreakerStore loadErrStore = new GestureCircuitBreakerStore(unreadable, loadListener, clock);
            check(loadErrStore.shouldAllowEnhanced(12345L), "load IOException never disables base / enhanced gate stays safe");
            check(!loadErrStore.isTripped(12346L) && !loadErrStore.isTripped(12347L), "repeated unreadable load never throws");
            check(loadEvents.size() == 1, "load error callback fired once within 10s throttle window, got " + loadEvents.size());
            check(loadErrStore.loadErrorCount() == 3, "all 3 load failures counted internally even when callbacks throttled");
            check(loadErrStore.lastErrorSummary() != null
                    && loadErrStore.lastErrorSummary().startsWith("load ")
                    && loadErrStore.lastErrorSummary().contains("FileNotFoundException"),
                    "lastErrorSummary captures load exception class");
            fakeClock[0] += 10_001L;
            check(loadErrStore.shouldAllowEnhanced(12348L), "post-throttle load still non-throwing");
            check(loadEvents.size() == 2, "load error callback fires again after 10s throttle interval");

            // Listener itself throwing must never escape into pipeline.
            GestureCircuitBreakerStore throwingListenerStore = new GestureCircuitBreakerStore(
                    unreadable, new GestureCircuitBreakerStore.ErrorListener() {
                        @Override public void onStoreError(String op, String summary, Throwable error) {
                            throw new RuntimeException("listener boom");
                        }
                    });
            check(throwingListenerStore.shouldAllowEnhanced(999L), "throwing ErrorListener never breaks store read");

            // 8. persist() Throwable path: parent directory is an existing regular file so tmp creation fails.
            File blockerFile = new File(dir, "blocker_regular_file");
            Files.write(blockerFile.toPath(), new byte[]{1, 2, 3});
            File unwritableTarget = new File(blockerFile, "child_breaker.txt");
            final List<String> persistEvents = new java.util.ArrayList<>();
            fakeClock[0] = 2_000_000L;
            GestureCircuitBreakerStore persistErrStore = new GestureCircuitBreakerStore(
                    unwritableTarget,
                    new GestureCircuitBreakerStore.ErrorListener() {
                        @Override public void onStoreError(String op, String summary, Throwable error) {
                            check("persist".equals(op), "persist error callback op tag");
                            persistEvents.add(summary);
                        }
                    }, clock);
            persistErrStore.recordCrash(2_000_001L);
            persistErrStore.recordCrash(2_000_002L);
            persistErrStore.recordCrash(2_000_003L);
            check(persistEvents.size() == 1, "persist failure callback throttled to 1 call in 10s, got " + persistEvents.size());
            check(persistErrStore.persistErrorCount() == 3, "persistErrorCount tracks all 3 persist failures");
            check(persistErrStore.lastErrorSummary() != null && persistErrStore.lastErrorSummary().startsWith("persist "),
                    "persist failure updates lastErrorSummary");
            check(!new File(unwritableTarget.getPath() + ".tmp").exists(), "failed persist leaves no .tmp file");
            fakeClock[0] += 10_001L;
            persistErrStore.recordCrash(2_010_004L);
            check(persistEvents.size() == 2, "persist failure callback fires again after 10s interval");

            System.out.println("GestureCircuitBreakerStoreTest passed");
        } finally {
            deleteRecursively(dir);
        }
    }

    private static void deleteRecursively(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) deleteRecursively(k);
        }
        f.delete();
    }
}
