package io.github.c17hometoolkit;

public final class GncBridgePolicyTest {
    public static void main(String[] args) {
        // Entry gate: all conditions must pass; each single violation must veto.
        check(GncBridgePolicy.shouldBridge(true, true, true, false, 0, false, true, true, true),
                "all conditions satisfied must bridge");
        check(!GncBridgePolicy.shouldBridge(false, true, true, false, 0, false, true, true, true), "hookEnabled off");
        check(!GncBridgePolicy.shouldBridge(true, false, true, false, 0, false, true, true, true), "non-fallback handler");
        check(!GncBridgePolicy.shouldBridge(true, true, false, false, 0, false, true, true, true), "non-HOME target");
        check(!GncBridgePolicy.shouldBridge(true, true, true, true, 0, false, true, true, true), "landscape vetoed");
        check(!GncBridgePolicy.shouldBridge(true, true, true, false, 1, false, true, true, true), "selected trigger type vetoed");
        check(!GncBridgePolicy.shouldBridge(true, true, true, false, 0, true, true, true, true), "inSelected vetoed");
        check(!GncBridgePolicy.shouldBridge(true, true, true, false, 0, false, false, true, true), "not fully gestural vetoed");
        check(!GncBridgePolicy.shouldBridge(true, true, true, false, 0, false, true, false, true), "stock default home vetoed");
        check(!GncBridgePolicy.shouldBridge(true, true, true, false, 0, false, true, true, false), "bridge not installed vetoed");

        // Timing & curve parameters used by GncFinishBridge must satisfy physical constraints:
        // alpha reaches exact 0 before finish_callback is sent, and send completes before native 250ms D0 end.
        long finishDelay = GncBridgePolicy.finishSendDelayMs(250L);
        check(finishDelay == 238L, "default 250ms D0 sends finish_callback at 238ms");
        check(GncBridgePolicy.FADE_END_MS <= finishDelay, "alpha fade completes no later than finish_callback send");
        check(finishDelay < 250L, "finish_callback is sent before native 250ms D0 cleanup");
        check(GncBridgePolicy.finishSendDelayMs(60L) == 60L, "tiny duration clamps finish delay to >=60ms");

        // alphaScaleAt: boundary values, midpoint symmetry, range [0,1], monotonic non-increasing.
        check(close(GncBridgePolicy.alphaScaleAt(0L), 1f), "alphaScale at t=0 is 1");
        check(close(GncBridgePolicy.alphaScaleAt(110L), 1f), "alphaScale at fade start (110ms) is 1");
        check(close(GncBridgePolicy.alphaScaleAt(230L), 0f), "alphaScale at fade end (230ms) is exact 0");
        check(close(GncBridgePolicy.alphaScaleAt(300L), 0f), "alphaScale after fade end stays 0");
        check(close(GncBridgePolicy.alphaScaleAt(170L), 0.5f), "alphaScale at midpoint (170ms) is 0.5");
        float prev = 1f;
        for (long t = 0L; t <= 260L; t += 5L) {
            float v = GncBridgePolicy.alphaScaleAt(t);
            check(v >= 0f && v <= 1f, "alphaScale stays within [0,1] at t=" + t);
            check(v <= prev + 1e-6f, "alphaScale is monotonic non-increasing at t=" + t);
            prev = v;
        }

        // boostedStiffness: positive scaled by STIFFNESS_BOOST, non-positive/non-finite untouched.
        check(close(GncBridgePolicy.boostedStiffness(200f), 200f * GncBridgePolicy.STIFFNESS_BOOST),
                "stock stiffness 200 boosted by factor");
        check(GncBridgePolicy.boostedStiffness(0f) == 0f, "zero stiffness untouched");
        check(GncBridgePolicy.boostedStiffness(-5f) == -5f, "negative stiffness untouched");
        check(Float.isNaN(GncBridgePolicy.boostedStiffness(Float.NaN)), "NaN stiffness untouched");

        // isValidIconRect: accepts real in-screen icon rect, rejects empty/off-screen/oversized/NaN.
        check(GncBridgePolicy.isValidIconRect(184f, 1581f, 352f, 1749f, 1440, 3168),
                "real Niagara icon rect accepted");
        check(!GncBridgePolicy.isValidIconRect(0f, 0f, 0f, 0f, 1440, 3168), "empty rect rejected");
        check(!GncBridgePolicy.isValidIconRect(-200f, 100f, -10f, 260f, 1440, 3168), "off-screen left rejected");
        check(!GncBridgePolicy.isValidIconRect(100f, 3200f, 260f, 3360f, 1440, 3168), "off-screen bottom rejected");
        check(!GncBridgePolicy.isValidIconRect(0f, 0f, 1500f, 200f, 1440, 3168), "oversized width rejected");
        check(!GncBridgePolicy.isValidIconRect(Float.NaN, 100f, 200f, 200f, 1440, 3168), "NaN rect rejected");

        // shouldApplyAlphaEnvelope: immediate with accepted target, after grace window on no-reply.
        check(GncBridgePolicy.shouldApplyAlphaEnvelope(true, 10L), "accepted target envelopes before grace");
        check(!GncBridgePolicy.shouldApplyAlphaEnvelope(false, 30L), "no-reply waits during grace");
        check(GncBridgePolicy.shouldApplyAlphaEnvelope(false, 60L), "no-reply envelopes after grace");
        check(!GncBridgePolicy.shouldApplyAlphaEnvelope(true, -1L), "negative elapsed rejected");
        check(!GncBridgePolicy.shouldApplyAlphaEnvelope(true, 700L), "stale elapsed rejected");

        // Normal flow: session stays active through finish window; after send, timeout is a no-op.
        GncBridgePolicy p = new GncBridgePolicy();
        GncBridgePolicy.Decision b1 = p.beginGesture(1000L, 250L);
        check(!b1.flushPrevious, "first gesture has nothing to flush");
        long seq1 = p.currentSeq();
        long timeout1 = p.timeoutAtMs();
        check(p.bindFactory(true), "bind fresh factory");
        p.noteReply(true);
        check(p.isSessionActive(1230L), "session active during finish window");
        check(!p.isCallbackSent(), "callback not sent before finish window");
        p.markCallbackSent();
        check(p.isCallbackSent(), "markCallbackSent recorded");
        check(p.isSessionActive(timeout1 - 1L), "session still active before timeout after send");
        GncBridgePolicy.Decision toutAfterSend = p.onTimeout(timeout1);
        check(!toutAfterSend.sendCurrent && !toutAfterSend.showHomeFallback, "timeout after send is a pure no-op");
        check(!p.isSessionActive(timeout1 + 1L), "session inactive after timeout");
        check(!p.isTimerCurrent(seq1), "timer seq invalidated after session end");

        // Late timeout (finish window somehow missed): never sends a late callback; runs home fallback once.
        GncBridgePolicy late = new GncBridgePolicy();
        late.beginGesture(2000L, 250L);
        long lateSeq = late.currentSeq();
        long lateTimeout = late.timeoutAtMs();
        late.bindFactory(true);
        late.noteReply(true);
        check(late.isTimerCurrent(lateSeq), "timer current before timeout");
        check(!late.onTimeout(lateTimeout - 1L).showHomeFallback, "timeout not fired 1ms early");
        GncBridgePolicy.Decision lateFire = late.onTimeout(lateTimeout);
        check(!lateFire.sendCurrent, "timeout never requests a late finish_callback");
        check(lateFire.showHomeFallback && "timeout_no_reply".equals(lateFire.reason),
                "late timeout only triggers home surface backstop");
        check(!late.isTimerCurrent(lateSeq), "timeout closes session");

        // Timeout without any reply: never fabricates a callback, shows home leash as fallback.
        GncBridgePolicy noReply = new GncBridgePolicy();
        noReply.beginGesture(3000L, 250L);
        noReply.bindFactory(true);
        noReply.noteReply(false);
        GncBridgePolicy.Decision nrFire = noReply.onTimeout(noReply.timeoutAtMs());
        check(!nrFire.sendCurrent && nrFire.showHomeFallback && "timeout_no_reply".equals(nrFire.reason),
                "timeout without reply never sends synthetic message and shows home fallback");

        // Chain swipes: previous bound-but-unsent gesture is flushed on next begin.
        GncBridgePolicy chain = new GncBridgePolicy();
        chain.beginGesture(4000L, 250L);
        long oldSeq = chain.currentSeq();
        chain.bindFactory(true);
        GncBridgePolicy.Decision b2 = chain.beginGesture(4100L, 250L);
        check(b2.flushPrevious, "chained begin flushes previous unsent factory");
        check(!b2.sendCurrent, "chained begin does not immediately send current callback");
        check(!chain.isTimerCurrent(oldSeq), "chained begin invalidates previous timeout seq");

        // Already-sent previous gesture is NOT flushed again on next begin.
        chain.bindFactory(true);
        chain.noteReply(true);
        chain.markCallbackSent();
        GncBridgePolicy.Decision next = chain.beginGesture(4400L, 250L);
        check(!next.flushPrevious, "already-sent gesture must not be flushed twice on next begin");

        // Previous gesture with NO factory bound is NOT flushed on next begin (nothing to send to).
        GncBridgePolicy unboundChain = new GncBridgePolicy();
        unboundChain.beginGesture(4500L, 250L);
        GncBridgePolicy.Decision ub2 = unboundChain.beginGesture(4530L, 250L);
        check(!ub2.flushPrevious, "unbound previous session must not flush");

        // Early release on valid reply + accepted icon rect (prevents static launcher-side icon pin).
        GncBridgePolicy early = new GncBridgePolicy();
        check(!early.shouldReleaseOnReply(true, true), "inactive session must not early-release");
        early.beginGesture(1500L, 250L);
        early.bindFactory(true);
        check(!early.shouldReleaseOnReply(false, true), "invalid callback must not early-release");
        check(!early.shouldReleaseOnReply(true, false), "missing icon rect must not early-release");
        early.noteReply(true);
        check(early.shouldReleaseOnReply(true, true), "valid reply with icon rect must early-release");
        early.markCallbackSent();
        check(!early.shouldReleaseOnReply(true, true), "duplicate reply must not early-release twice");
        check(early.isSessionActive(1550L), "session stays active for spring retarget and alpha envelope after early release");
        GncBridgePolicy.Decision earlyTout = early.onTimeout(early.timeoutAtMs());
        check(!earlyTout.sendCurrent && !earlyTout.showHomeFallback, "timeout after early release is a no-op");
        early.beginGesture(1600L, 250L);
        early.bindFactory(true);
        early.noteReply(true);
        early.markCallbackSent();
        check(!early.beginGesture(1680L, 250L).flushPrevious, "chained swipe after early release must not flush twice");

        // Aborted gesture is immediately inactive.
        GncBridgePolicy noFactory = new GncBridgePolicy();
        noFactory.beginGesture(5000L, 250L);
        check(!noFactory.bindFactory(false), "null or stale factory rejected");
        noFactory.abortGesture();
        check(!noFactory.isSessionActive(5010L), "aborted gesture inactive immediately");

        System.out.println("GncBridgePolicyTest passed");
    }

    private static boolean close(float a, float b) {
        return Math.abs(a - b) < 1e-5f;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
