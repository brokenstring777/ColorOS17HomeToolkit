package io.github.c17hometoolkit;

/**
 * Pure-Java parameters and session-lifecycle policy for the GNC (gesture_nav_contract_v1)
 * spring-retarget home bridge on OplusLauncher 17.6.4.
 *
 * <p>Verified mechanism on device (versionCode 170060004):
 * <ul>
 *   <li>Stock D0 portrait duration is 250ms. SwipeToHomeAnimCreator drives the app window leash
 *       through a CustomRectFSpringAnim (ck2) initialized toward a bottom virtual slot because
 *       ip3.w is empty when buildSpringAnimation runs. The leash is removed when D0's own t
 *       animation finishes (~250ms); sending ip3.z early does not remove the leash earlier.</li>
 *   <li>Niagara's reply arrives ~25-35ms after D0 with the real icon rect (w), but with S3=false
 *       ip3.accept only updates w and never retargets the running ck2 spring (factory B is null)
 *       nor reaches ip3.G's finish_callback send point (callback y stays false).</li>
 * </ul>
 *
 * <p>Bridge strategy: leave D0 unpressed at 250ms and show the home surface immediately; retarget
 * the running ck2 spring once to the accepted icon rect via ck2.G(pos, -1f) with boosted stiffness
 * (keeping stock damping ratio, no overshoot); smoothly envelope the per-frame output leash alpha
 * (g99.b) to exact 0 by {@link #FADE_END_MS} (slightly ahead of arrival so the last fade happens
 * right on the icon); send the real finish_callback once inside the finish window (default 238ms,
 * before native 250ms cleanup); and never fabricate a late finish_callback on timeout.
 * All timestamps are caller-supplied uptimeMillis values so the policy runs on host JVM tests.
 */
final class GncBridgePolicy {
    /** Position/size spring stiffness multiplier (native 200 -> 1200, stock damping ratio kept). */
    static final float STIFFNESS_BOOST = 6.0f;
    /** Output leash alpha smoothstep fade window relative to D0 start (ms). */
    static final float FADE_START_MS = 110f;
    static final float FADE_END_MS = 230f;
    /** Lead time before D0 duration to send the single official finish_callback (250-12=238ms). */
    static final long FINISH_SEND_LEAD_MS = 12L;
    static final long TIMEOUT_MARGIN_MS = 150L;
    /** Grace window waiting for launcher reply before enabling smooth fade-out on no-reply gestures. */
    static final long NO_REPLY_FADE_GRACE_MS = 60L;
    static final long ALPHA_ENVELOPE_MAX_ELAPSED_MS = 600L;

    static final class Decision {
        final boolean flushPrevious;
        final boolean sendCurrent;
        final boolean showHomeFallback;
        final String reason;

        Decision(boolean flushPrevious, boolean sendCurrent, boolean showHomeFallback, String reason) {
            this.flushPrevious = flushPrevious;
            this.sendCurrent = sendCurrent;
            this.showHomeFallback = showHomeFallback;
            this.reason = reason;
        }

        static Decision none() {
            return new Decision(false, false, false, "none");
        }
    }

    private long seq = 0L;
    private boolean active = false;
    private long timeoutAtMs = 0L;
    private boolean factoryBound = false;
    private boolean replyReady = false;
    private boolean callbackSent = false;

    /** Delay after D0 start for the single finish_callback send (clamped to >=60ms). */
    static long finishSendDelayMs(long durationMs) {
        return Math.max(60L, durationMs - FINISH_SEND_LEAD_MS);
    }

    /** Multiplier for output leash alpha in [0,1]: smoothstep fade from FADE_START_MS to FADE_END_MS. */
    static float alphaScaleAt(long elapsedMs) {
        if (FADE_END_MS <= FADE_START_MS) {
            return elapsedMs < (long) FADE_END_MS ? 1f : 0f;
        }
        float u = ((float) elapsedMs - FADE_START_MS) / (FADE_END_MS - FADE_START_MS);
        if (u <= 0f) return 1f;
        if (u >= 1f) return 0f;
        float smooth = u * u * (3f - 2f * u);
        float factor = 1f - smooth;
        if (factor < 0f) return 0f;
        if (factor > 1f) return 1f;
        return factor;
    }

    /** Scale a positive stock stiffness field by STIFFNESS_BOOST; leave non-positive values untouched. */
    static float boostedStiffness(float stockStiffness) {
        if (stockStiffness <= 0f || Float.isNaN(stockStiffness) || Float.isInfinite(stockStiffness)) {
            return stockStiffness;
        }
        return stockStiffness * STIFFNESS_BOOST;
    }

    /** Validates a launcher-supplied icon RectF in screen pixel coordinates before spring retargeting. */
    static boolean isValidIconRect(float left, float top, float right, float bottom, int screenW, int screenH) {
        if (!Float.isFinite(left) || !Float.isFinite(top)
                || !Float.isFinite(right) || !Float.isFinite(bottom)) {
            return false;
        }
        float w = right - left;
        float h = bottom - top;
        if (w <= 1f || h <= 1f) return false;
        if (screenW > 0 && screenH > 0) {
            if (right <= 0f || bottom <= 0f || left >= screenW || top >= screenH) return false;
            if (w > screenW || h > screenH) return false;
        }
        return true;
    }

    /** True when output alpha envelope should run: immediately once icon target accepted, or after grace on no-reply. */
    static boolean shouldApplyAlphaEnvelope(boolean hasAcceptedTarget, long elapsedMs) {
        if (elapsedMs < 0L || elapsedMs > ALPHA_ENVELOPE_MAX_ELAPSED_MS) return false;
        return hasAcceptedTarget || elapsedMs >= NO_REPLY_FADE_GRACE_MS;
    }

    /**
     * Strict preconditions: only portrait, non-recents, non-landscape, fully gestural HOME exits to a
     * non-stock (third-party) default desktop on a supported launcher with a live installed bridge.
     */
    static boolean shouldBridge(boolean hookEnabled, boolean isFallback, boolean isHomeTarget,
                                boolean isLandscape, int triggerSelectedType, boolean inSelectedFlag,
                                boolean isFullyGestural, boolean thirdPartyHome, boolean bridgeInstalled) {
        return hookEnabled && bridgeInstalled && isFallback && isHomeTarget && !isLandscape
                && triggerSelectedType == 0 && !inSelectedFlag && isFullyGestural && thirdPartyHome;
    }

    /**
     * Starts a new bridged gesture, invalidating prior timer callbacks by incrementing seq.
     * If the previous gesture had bound a factory but had not sent its callback yet, requests a
     * best-effort flush on the previous factory instance so its leash is not left dangling.
     */
    Decision beginGesture(long nowMs, long durationMs) {
        boolean needFlush = active && factoryBound && !callbackSent;
        seq++;
        active = true;
        factoryBound = false;
        replyReady = false;
        callbackSent = false;
        timeoutAtMs = nowMs + durationMs + TIMEOUT_MARGIN_MS;
        return new Decision(needFlush, false, false, needFlush ? "begin_flush_prev" : "begin");
    }

    long currentSeq() {
        return seq;
    }

    long timeoutAtMs() {
        return timeoutAtMs;
    }

    /** True while the timeout backstop has not yet fired for this gesture. */
    boolean isTimerCurrent(long taskSeq) {
        return seq == taskSeq && active;
    }

    /** True for live timer runnables belonging to the newest unfinished gesture. */
    boolean isCurrentSeq(long taskSeq) {
        return seq == taskSeq && active;
    }

    /**
     * True while the bridge session is within its active window (timeout + 300ms grace).
     */
    boolean isSessionActive(long nowMs) {
        return active && nowMs < timeoutAtMs + 300L;
    }

    /** Bind this gesture's home factory instance. Returns false if session inactive or stale. */
    boolean bindFactory(boolean isFreshFactory) {
        if (!active || !isFreshFactory) return false;
        factoryBound = true;
        return true;
    }

    /** Abandon bridge control so legacy behavior runs. */
    void abortGesture() {
        active = false;
    }

    /** Records whether this gesture's factory has received a valid reply callback (z with replyTo). */
    void noteReply(boolean validCallback) {
        if (!active || callbackSent || !validCallback) return;
        replyReady = true;
    }

    boolean isReplyReady() {
        return replyReady;
    }

    /** Marks callback as sent by the caller (early reply, finish window, or chain flush); idempotent. */
    void markCallbackSent() {
        callbackSent = true;
    }

    /**
     * True when finish_callback should be released immediately on launcher reply (both a valid
     * replyTo callback and an accepted icon rect are present). On OplusLauncher S3=false, ip3.x
     * (SurfaceControl) is never driven, so holding finish_callback until the finish window leaves
     * a static launcher-side icon overlay pinned at rest while the home list animates underneath.
     */
    boolean shouldReleaseOnReply(boolean validCallback, boolean hasAcceptedRect) {
        return active && !callbackSent && validCallback && hasAcceptedRect;
    }

    boolean isCallbackSent() {
        return callbackSent;
    }

    /**
     * Backstop (duration + 150ms): close session and report whether home surface backstop is needed.
     * Never requests sending a late finish_callback here: callbacks are only sent inside the
     * scheduled finish window or flushed once on supersession.
     */
    Decision onTimeout(long nowMs) {
        if (!active || nowMs < timeoutAtMs) return Decision.none();
        active = false;
        if (callbackSent) return Decision.none();
        return new Decision(false, false, true, "timeout_no_reply");
    }
}
