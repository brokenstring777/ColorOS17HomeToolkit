package io.github.c17hometoolkit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure-Java policy for M4 bidirectional interruptible handover, rc9-compliant merge yielding,
 * homeLeash exclusive write arbitration, bounded concurrency eviction, and idempotent finish.
 * Zero Android dependencies; covered directly by host JVM unit tests.
 */
final class InterruptHandoverPolicy {
    /** WMShell transition type for Recents swipe-up gesture (from rc9 / M4-pre evidence). */
    static final int TRANSIT_RECENTS = 1021;
    /** WMShell transition flag bit indicating Recents transition handoff. */
    static final int TRANSIT_FLAG_RECENTS = 128;

    /** Maximum validity window for a captured mid-flight launch snapshot. */
    static final long HANDOVER_TTL_MS = 400L;
    /** Duration over which an interrupted mid-flight rect/corner blends into incoming drag/close. */
    static final long HANDOVER_BLEND_DURATION_MS = 160L;
    /** Max edge delta (px) considered continuous without anti-jump suppression. */
    static final float JUMP_SUPPRESS_POS_EPS_PX = 24.0f;
    /** Max corner radius delta (px) considered continuous without anti-jump suppression. */
    static final float JUMP_SUPPRESS_CORNER_EPS_PX = 12.0f;

    /** Hard cap on concurrent active launch sessions inside PrivilegedLaunchRunner. */
    static final int MAX_CONCURRENT_SESSIONS = 4;

    enum MergeKind { MERGE, TAKEOVER, CONSUMED, ABORT }

    enum MergeAction { REJECT_YIELD_RECENTS, CLEANUP_NON_RECENTS }

    enum HomeLeashOwner { NONE, M1_CLOSING, M3_OPENING }

    static final class MergeDecision {
        final MergeAction action;
        final boolean applyMergeTx;
        final boolean closeMergeTx;
        final boolean releaseInfoSurfaces;
        final boolean callMergeCb;
        final boolean resetOpenLeash;
        final boolean resetHomeLeash;
        final boolean removeIconLayer;
        final boolean callOwnFinishCb;
        final boolean captureHandoverSnapshot;
        final String reason;

        MergeDecision(MergeAction action,
                      boolean applyMergeTx,
                      boolean closeMergeTx,
                      boolean releaseInfoSurfaces,
                      boolean callMergeCb,
                      boolean resetOpenLeash,
                      boolean resetHomeLeash,
                      boolean removeIconLayer,
                      boolean callOwnFinishCb,
                      boolean captureHandoverSnapshot,
                      String reason) {
            this.action = action;
            this.applyMergeTx = applyMergeTx;
            this.closeMergeTx = closeMergeTx;
            this.releaseInfoSurfaces = releaseInfoSurfaces;
            this.callMergeCb = callMergeCb;
            this.resetOpenLeash = resetOpenLeash;
            this.resetHomeLeash = resetHomeLeash;
            this.removeIconLayer = removeIconLayer;
            this.callOwnFinishCb = callOwnFinishCb;
            this.captureHandoverSnapshot = captureHandoverSnapshot;
            this.reason = reason;
        }
    }

    /** Immutable snapshot captured at the instant an OPENING launch yields to a Recents merge. */
    static final class HandoverSnapshot {
        final int taskId;
        final long gen;
        final String componentKey;
        final long capturedAtMs;
        final long ttlMs;
        final float left;
        final float top;
        final float right;
        final float bottom;
        final float cornerR;
        final float winAlpha;
        final float vxPxPerSec;
        final float vyPxPerSec;
        final float vwPxPerSec;
        final float vrPerSec;
        final float fullW;
        final float fullH;
        final float displayCornerR;
        final boolean fromCk2Predict;

        HandoverSnapshot(int taskId, long gen, String componentKey, long capturedAtMs, long ttlMs,
                         float left, float top, float right, float bottom,
                         float cornerR, float winAlpha,
                         float vxPxPerSec, float vyPxPerSec, float vwPxPerSec, float vrPerSec,
                         float fullW, float fullH, float displayCornerR, boolean fromCk2Predict) {
            this.taskId = taskId;
            this.gen = gen;
            this.componentKey = componentKey == null ? "" : componentKey;
            this.capturedAtMs = capturedAtMs;
            this.ttlMs = clampTtl(ttlMs);
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.cornerR = Math.max(0f, Float.isFinite(cornerR) ? cornerR : 0f);
            this.winAlpha = clamp01(Float.isFinite(winAlpha) ? winAlpha : 1f);
            this.vxPxPerSec = finiteOrZero(vxPxPerSec);
            this.vyPxPerSec = finiteOrZero(vyPxPerSec);
            this.vwPxPerSec = finiteOrZero(vwPxPerSec);
            this.vrPerSec = finiteOrZero(vrPerSec);
            this.fullW = Math.max(1f, finiteOrZero(fullW));
            this.fullH = Math.max(1f, finiteOrZero(fullH));
            this.displayCornerR = Math.max(0f, finiteOrZero(displayCornerR));
            this.fromCk2Predict = fromCk2Predict;
        }

        boolean isValidAt(long nowMs) {
            if (taskId <= 0 || !isValidRect(left, top, right, bottom)) return false;
            long age = nowMs - capturedAtMs;
            return age >= 0L && age <= ttlMs;
        }

        boolean matchesTask(int queryTaskId, long nowMs) {
            return queryTaskId > 0 && taskId == queryTaskId && isValidAt(nowMs);
        }

        boolean matches(int queryTaskId, long queryGen, long nowMs) {
            return matchesTask(queryTaskId, nowMs) && (queryGen <= 0L || gen == queryGen);
        }

        float width() {
            return right - left;
        }

        float height() {
            return bottom - top;
        }

        float centerX() {
            return (left + right) * 0.5f;
        }

        float centerY() {
            return (top + bottom) * 0.5f;
        }
    }

    /** Thread-safe bounded snapshot store keyed by taskId with TTL pruning. */
    static final class HandoverStore {
        private final int maxEntries;
        private final LinkedHashMap<Integer, HandoverSnapshot> map =
                new LinkedHashMap<>(8, 0.75f, true);

        HandoverStore() {
            this(MAX_CONCURRENT_SESSIONS);
        }

        HandoverStore(int maxEntries) {
            this.maxEntries = Math.max(1, maxEntries);
        }

        synchronized void put(HandoverSnapshot snap, long nowMs) {
            if (snap == null || snap.taskId <= 0 || !isValidRect(snap.left, snap.top, snap.right, snap.bottom)) {
                return;
            }
            pruneExpired(nowMs);
            map.put(snap.taskId, snap);
            while (map.size() > maxEntries) {
                Iterator<Map.Entry<Integer, HandoverSnapshot>> it = map.entrySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                } else {
                    break;
                }
            }
        }

        synchronized HandoverSnapshot peekValid(int taskId, long nowMs) {
            pruneExpired(nowMs);
            HandoverSnapshot s = map.get(taskId);
            if (s == null || !s.matchesTask(taskId, nowMs)) return null;
            return s;
        }

        synchronized HandoverSnapshot peekValidWithGen(int taskId, long gen, long nowMs) {
            pruneExpired(nowMs);
            HandoverSnapshot s = map.get(taskId);
            if (s == null || !s.matches(taskId, gen, nowMs)) return null;
            return s;
        }

        synchronized boolean removeIfMatch(int taskId, long gen) {
            HandoverSnapshot s = map.get(taskId);
            if (s == null) return false;
            if (gen > 0L && s.gen != gen) return false;
            map.remove(taskId);
            return true;
        }

        synchronized void removeTask(int taskId) {
            map.remove(taskId);
        }

        synchronized int size() {
            return map.size();
        }

        synchronized void pruneExpired(long nowMs) {
            Iterator<Map.Entry<Integer, HandoverSnapshot>> it = map.entrySet().iterator();
            while (it.hasNext()) {
                HandoverSnapshot s = it.next().getValue();
                if (!s.isValidAt(nowMs)) {
                    it.remove();
                }
            }
        }

        synchronized void clear() {
            map.clear();
        }
    }

    /** Lightweight metadata for deterministic bounded-capacity eviction. */
    static final class SessionMeta {
        final int taskId;
        final long gen;
        final long startNs;

        SessionMeta(int taskId, long gen, long startNs) {
            this.taskId = taskId;
            this.gen = gen;
            this.startNs = startNs;
        }
    }

    /** Idempotent single-shot callback guard preventing duplicate finish/release across races. */
    static final class FinishOnceGuard {
        private final AtomicBoolean done = new AtomicBoolean(false);
        private final AtomicReference<String> reasonRef = new AtomicReference<>("");

        boolean tryFinish(String reason) {
            if (done.compareAndSet(false, true)) {
                reasonRef.set(reason == null ? "" : reason);
                return true;
            }
            return false;
        }

        boolean isFinished() {
            return done.get();
        }

        String finishReason() {
            return reasonRef.get();
        }
    }

    private InterruptHandoverPolicy() {}

    static boolean isRecentsTransition(int type, int flags) {
        return type == TRANSIT_RECENTS || (flags & TRANSIT_FLAG_RECENTS) != 0;
    }

    /**
     * Classifies an incoming RemoteTransition lifecycle event strictly following rc9.txt:
     * NEVER apply mergeT and NEVER call mergeCb.onTransitionFinished(). On Recents yield
     * (type=1021 or flags&128), also NEVER reset openLeash to full-screen square corners.
     */
    static MergeDecision decideMerge(MergeKind kind, int type, int flags) {
        if (kind == null) {
            return new MergeDecision(MergeAction.CLEANUP_NON_RECENTS,
                    false, false, false, false, true, true, true, true, false, "null_kind_cleanup");
        }
        if ((kind == MergeKind.MERGE || kind == MergeKind.TAKEOVER)
                && isRecentsTransition(type, flags)) {
            return new MergeDecision(MergeAction.REJECT_YIELD_RECENTS,
                    false,   // applyMergeTx: strictly forbidden by rc9.txt
                    true,    // closeMergeTx: mergeT.close()
                    true,    // releaseInfoSurfaces: info.releaseAllSurfaces()
                    false,   // callMergeCb: strictly forbidden (kills type=1021!)
                    false,   // resetOpenLeash: strictly forbidden (causes 1-frame square flash!)
                    true,    // resetHomeLeash: subject to homeLeash ownership arbitration
                    true,    // removeIconLayer: remove temporary C17M3Icon
                    true,    // callOwnFinishCb: finish ONLY our own launch transition
                    true,    // captureHandoverSnapshot: feed InterruptHandoverAdapter
                    kind == MergeKind.TAKEOVER ? "rc9_takeover_yield_recents" : "rc9_reject_yield_recents");
        }
        switch (kind) {
            case MERGE:
                return new MergeDecision(MergeAction.CLEANUP_NON_RECENTS,
                        false, true, true, false, true, true, true, true, false, "merge_non_recents_cleanup");
            case TAKEOVER:
                return new MergeDecision(MergeAction.CLEANUP_NON_RECENTS,
                        false, true, true, false, true, true, true, true, false, "takeover_non_recents_cleanup");
            case CONSUMED:
                return new MergeDecision(MergeAction.CLEANUP_NON_RECENTS,
                        false, false, false, false, true, true, true, true, false, "consumed_cleanup");
            case ABORT:
            default:
                return new MergeDecision(MergeAction.CLEANUP_NON_RECENTS,
                        false, false, false, false, true, true, true, true, false, "abort_cleanup");
        }
    }

    /** Exclusive homeLeash write arbitration: M1 closing/timeout must yield to active M3 OPENING. */
    static boolean canWriteHomeLeash(HomeLeashOwner requester,
                                     boolean hasActiveOpening,
                                     boolean hasActiveClosing) {
        if (requester == null || requester == HomeLeashOwner.NONE) return false;
        if (requester == HomeLeashOwner.M3_OPENING) return true;
        // M1_CLOSING may write/reset homeLeash only while no M3 OPENING session owns it.
        return !hasActiveOpening && (hasActiveClosing || true);
    }

    static boolean canM1ResetHomeLeash(boolean hasActiveOpening, long currentSeq, long scheduledSeq) {
        return !hasActiveOpening && currentSeq == scheduledSeq;
    }

    /** Guard for in-flight same-taskId CLOSING -> OPENING in-place retarget branch. */
    static boolean shouldRetargetClosingToOpening(boolean hasActiveClosing,
                                                  String closingComponentKey,
                                                  String requestComponentKey,
                                                  boolean breakerTripped,
                                                  boolean triggerSelected) {
        if (breakerTripped || triggerSelected || !hasActiveClosing) return false;
        if (closingComponentKey == null || closingComponentKey.isEmpty()
                || requestComponentKey == null || requestComponentKey.isEmpty()) {
            return false;
        }
        return closingComponentKey.equals(requestComponentKey);
    }

    /**
     * Deterministically selects oldest sessions to evict so remaining count <= maxAllowed.
     * Sort order: (startNs ASC, gen ASC, taskId ASC).
     */
    static List<SessionMeta> selectEvictions(List<SessionMeta> active, int maxAllowed) {
        if (active == null || active.isEmpty()) return Collections.emptyList();
        int cap = Math.max(0, maxAllowed);
        if (active.size() <= cap) return Collections.emptyList();
        List<SessionMeta> sorted = new ArrayList<>(active);
        Collections.sort(sorted, new Comparator<SessionMeta>() {
            @Override
            public int compare(SessionMeta a, SessionMeta b) {
                int c = Long.compare(a.startNs, b.startNs);
                if (c != 0) return c;
                c = Long.compare(a.gen, b.gen);
                if (c != 0) return c;
                return Integer.compare(a.taskId, b.taskId);
            }
        });
        int evictCount = sorted.size() - cap;
        return Collections.unmodifiableList(new ArrayList<>(sorted.subList(0, evictCount)));
    }

    /** Smoothstep blend progress in [0, 1] (zero slope at both ends): 0 at t<=0, 1 at t>=duration. */
    static double blendWeight(long elapsedMs, long durationMs) {
        if (durationMs <= 0L) return 1.0;
        if (elapsedMs <= 0L) return 0.0;
        if (elapsedMs >= durationMs) return 1.0;
        double u = (double) elapsedMs / (double) durationMs;
        return u * u * (3.0 - 2.0 * u);
    }

    static boolean hasSignificantJump(float snapL, float snapT, float snapR, float snapB, float snapCornerR,
                                      float inL, float inT, float inR, float inB, float inCornerR) {
        float maxEdge = Math.max(
                Math.max(Math.abs(snapL - inL), Math.abs(snapT - inT)),
                Math.max(Math.abs(snapR - inR), Math.abs(snapB - inB)));
        if (maxEdge > JUMP_SUPPRESS_POS_EPS_PX) return true;
        return Math.abs(snapCornerR - inCornerR) > JUMP_SUPPRESS_CORNER_EPS_PX;
    }

    static boolean shouldSuppressFullScreenJump(HandoverSnapshot snap,
                                                float inL, float inT, float inR, float inB,
                                                float inCornerR, long nowMs, long durationMs) {
        return shouldSuppressFullScreenJumpFromStart(snap, snap == null ? 0L : snap.capturedAtMs,
                inL, inT, inR, inB, inCornerR, nowMs, durationMs);
    }

    /**
     * Same as {@link #shouldSuppressFullScreenJump} but measures blend progress from an explicit
     * {@code blendStartMs} (e.g., first actual drag/D0 frame delivered by WMShell) while still
     * enforcing {@code snap.isValidAt(nowMs)} TTL expiration.
     */
    static boolean shouldSuppressFullScreenJumpFromStart(HandoverSnapshot snap, long blendStartMs,
                                                         float inL, float inT, float inR, float inB,
                                                         float inCornerR, long nowMs, long durationMs) {
        if (snap == null || !snap.isValidAt(nowMs)) return false;
        long start = blendStartMs > 0L ? blendStartMs : snap.capturedAtMs;
        if (nowMs - start >= durationMs) return false;
        return hasSignificantJump(snap.left, snap.top, snap.right, snap.bottom, snap.cornerR,
                inL, inT, inR, inB, inCornerR);
    }

    static float[] blendRect(HandoverSnapshot snap,
                             float inL, float inT, float inR, float inB,
                             long nowMs, long durationMs) {
        return blendRectFromStart(snap, snap == null ? 0L : snap.capturedAtMs,
                inL, inT, inR, inB, nowMs, durationMs);
    }

    static float[] blendRectFromStart(HandoverSnapshot snap, long blendStartMs,
                                      float inL, float inT, float inR, float inB,
                                      long nowMs, long durationMs) {
        if (snap == null || !snap.isValidAt(nowMs) || !isValidRect(inL, inT, inR, inB)) {
            return new float[]{inL, inT, inR, inB};
        }
        long start = blendStartMs > 0L ? blendStartMs : snap.capturedAtMs;
        double w = blendWeight(nowMs - start, durationMs);
        if (w >= 1.0) return new float[]{inL, inT, inR, inB};
        float wf = (float) w;
        return new float[]{
                lerp(snap.left, inL, wf),
                lerp(snap.top, inT, wf),
                lerp(snap.right, inR, wf),
                lerp(snap.bottom, inB, wf)
        };
    }

    static float blendCornerRadius(HandoverSnapshot snap, float inCornerR, long nowMs, long durationMs) {
        return blendCornerRadiusFromStart(snap, snap == null ? 0L : snap.capturedAtMs,
                inCornerR, nowMs, durationMs);
    }

    static float blendCornerRadiusFromStart(HandoverSnapshot snap, long blendStartMs,
                                            float inCornerR, long nowMs, long durationMs) {
        float cleanIn = Math.max(0f, finiteOrZero(inCornerR));
        if (snap == null || !snap.isValidAt(nowMs)) return cleanIn;
        long start = blendStartMs > 0L ? blendStartMs : snap.capturedAtMs;
        double w = blendWeight(nowMs - start, durationMs);
        if (w >= 1.0) return cleanIn;
        return Math.max(0f, lerp(snap.cornerR, cleanIn, (float) w));
    }

    static float blendScale(HandoverSnapshot snap, float inScale, long nowMs, long durationMs) {
        float cleanIn = Math.max(0.01f, finiteOrZero(inScale));
        if (snap == null || !snap.isValidAt(nowMs) || snap.fullW <= 1f) return cleanIn;
        double w = blendWeight(nowMs - snap.capturedAtMs, durationMs);
        if (w >= 1.0) return cleanIn;
        float snapScale = Math.max(0.01f, Math.min(1.0f, snap.width() / snap.fullW));
        return Math.max(0.01f, lerp(snapScale, cleanIn, (float) w));
    }

    static boolean isValidRect(float left, float top, float right, float bottom) {
        if (!Float.isFinite(left) || !Float.isFinite(top)
                || !Float.isFinite(right) || !Float.isFinite(bottom)) {
            return false;
        }
        return (right - left) > 1.0f && (bottom - top) > 1.0f;
    }

    private static long clampTtl(long ttlMs) {
        if (ttlMs <= 0L) return HANDOVER_TTL_MS;
        return Math.min(ttlMs, 1000L);
    }

    private static float lerp(float a, float b, float w) {
        return a + (b - a) * w;
    }

    private static float finiteOrZero(float v) {
        return Float.isFinite(v) ? v : 0f;
    }

    private static float clamp01(float v) {
        if (v <= 0f) return 0f;
        if (v >= 1f) return 1f;
        return v;
    }
}
