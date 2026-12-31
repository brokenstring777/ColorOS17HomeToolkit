package io.github.c17hometoolkit;

public final class GestureCircuitBreakerPolicyTest {
    public static void main(String[] args) {
        // 1. Default 60s / threshold 4: 1..3 crashes must not trip; 4th within window trips and latches.
        GestureCircuitBreakerPolicy p = new GestureCircuitBreakerPolicy();
        check(p.windowMs() == 60_000L && p.tripThreshold() == 4, "default window/threshold constants");
        check(!p.recordCrash(1_000L), "crash #1 must not trip");
        check(!p.recordCrash(2_000L), "crash #2 must not trip");
        check(!p.recordCrash(3_000L), "crash #3 must not trip");
        check(p.isTripped() == false && p.shouldAllowHook() == true && p.lastTripTimeMs() == -1L,
                "still healthy before 4th crash");
        check(p.crashCountInWindow(3_000L) == 3, "3 crashes counted in window");
        check(p.recordCrash(4_000L), "crash #4 within window must trip breaker");
        check(p.isTripped() && !p.shouldAllowHook(), "tripped latch blocks new hook");
        check(p.lastTripTimeMs() == 4_000L, "lastTripTimeMs records exact trip time");
        check(p.recordCrash(70_000L), "latch stays tripped even after window ages out old crashes");
        check(p.lastTripTimeMs() == 4_000L, "lastTripTimeMs is first trip instant (not moved by later crashes)");
        check(!p.shouldAllowHook(), "still disallowed while latched");
        check(p.crashCountInWindow(200_000L) == 0, "all old crashes pruned at 200s without unlatching");
        check(p.isTripped() && !p.shouldAllowHook(), "latch remains open even with 0 crashes in current window");

        // 2. Exact 59,999ms vs 60,000ms window boundary (half-open (now-windowMs, now]).
        GestureCircuitBreakerPolicy a59999 = new GestureCircuitBreakerPolicy();
        check(!a59999.recordCrash(0L), "A crash1 at 0");
        check(!a59999.recordCrash(1_000L), "A crash2 at 1000");
        check(!a59999.recordCrash(2_000L), "A crash3 at 2000");
        // Query at 59,999 before 4th crash: t=0 age = 59,999 < 60,000 -> still 3.
        check(a59999.crashCountInWindow(59_999L) == 3, "at 59,999ms t=0 still inside window");
        check(a59999.recordCrash(59_999L), "4th at 59,999ms with t=0 age 59,999ms must trip (4 in window)");
        check(a59999.crashCountInWindow(59_999L) == 4, "4 records present at 59,999ms");
        check(a59999.lastTripTimeMs() == 59_999L, "trip time 59,999 recorded");

        GestureCircuitBreakerPolicy b60000 = new GestureCircuitBreakerPolicy();
        check(!b60000.recordCrash(0L), "B crash1 at 0");
        check(!b60000.recordCrash(1_000L), "B crash2 at 1000");
        check(!b60000.recordCrash(2_000L), "B crash3 at 2000");
        // Query at 60,000: t=0 age == 60,000 -> outside half-open window (now - t < windowMs fails).
        check(b60000.crashCountInWindow(60_000L) == 2, "at exact 60,000ms t=0 slides out (2 remain)");
        check(!b60000.recordCrash(60_000L), "4th at 60,000ms has t=0 outside window -> only 3 inside -> no trip");
        check(b60000.crashCountInWindow(60_000L) == 3, "window contains 1000, 2000, 60000 only");
        check(b60000.lastTripTimeMs() == -1L, "no trip recorded for B");

        // 3. Old crashes slide out and allow subsequent bursts without tripping until a true window of 4.
        GestureCircuitBreakerPolicy c = new GestureCircuitBreakerPolicy();
        c.recordCrash(0L);
        c.recordCrash(10_000L);
        c.recordCrash(20_000L);
        check(c.crashCountInWindow(60_000L) == 2, "at 60s only 10s and 20s remain");
        check(!c.recordCrash(60_001L), "adding at 60,001ms gives 3 inside window -> no trip");
        check(c.crashCountInWindow(60_001L) == 3, "3 records inside at 60,001ms");
        check(c.recordCrash(60_002L), "adding at 60,002ms makes 4 inside window -> trips");

        // 4. Manual reset restores hook permission and requires fresh threshold count.
        GestureCircuitBreakerPolicy d = new GestureCircuitBreakerPolicy();
        d.recordCrash(10L);
        d.recordCrash(20L);
        d.recordCrash(30L);
        d.recordCrash(40L);
        check(d.isTripped(), "d tripped");
        d.reset();
        check(!d.isTripped() && d.shouldAllowHook() && d.crashCountInWindow(40L) == 0,
                "reset clears latch and window");
        check(!d.recordCrash(50L) && !d.recordCrash(60L) && !d.recordCrash(70L),
                "3 crashes after reset still allowed");
        check(d.recordCrash(80L), "4th after reset trips again");

        // 5. Custom window/threshold and backwards clock skew safety (never throws).
        GestureCircuitBreakerPolicy custom = new GestureCircuitBreakerPolicy(10_000L, 2);
        check(!custom.recordCrash(1_000L), "custom crash1 no trip");
        check(!custom.recordCrash(11_000L), "custom crash2 at exact window boundary slides #1 out -> 1 in window, no trip");
        check(custom.recordCrash(11_001L), "custom crash3 right after -> 2 inside 10s window -> trips");
        custom.reset();
        custom.recordCrash(10_000L);
        custom.recordCrash(5_000L); // backwards now clamped to 10,000 -> age 0
        check(custom.isTripped(), "backwards clock skew must not crash or produce negative ages");

        // 6. Constructor validation.
        expectIllegalArg(() -> new GestureCircuitBreakerPolicy(0L, 4), "zero window");
        expectIllegalArg(() -> new GestureCircuitBreakerPolicy(-1L, 4), "negative window");
        expectIllegalArg(() -> new GestureCircuitBreakerPolicy(60_000L, 0), "zero threshold");

        System.out.println("GestureCircuitBreakerPolicyTest passed");
    }

    private static void expectIllegalArg(Runnable r, String label) {
        boolean threw = false;
        try { r.run(); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "expected IllegalArgumentException for " + label);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }
}
