package io.github.c17hometoolkit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java multi-task transition director state machine for scheme 3 (two-way interruptible loop).
 * Zero Android dependency; thin shells translate {@link Decision} into Leash/finish/alpha/spring
 * actions, and must always initialize or retarget {@link ClosedFormSpring} from current (x, v)
 * so position and velocity remain C1-continuous on every transition.
 *
 * <p>All methods are {@code synchronized} so concurrent callbacks from launcher main thread and
 * bridge looper threads cannot race gen tokens or orphan timers.
 */
final class TransitionDirectorPolicy {
    static final long DEFAULT_ORPHAN_TIMEOUT_MS = 4000L;
    static final int DEFAULT_MAX_CONCURRENT_SLOTS = 4;
    static final int DEFAULT_MAX_RETAINED_IDLE_SLOTS = 64;

    enum State { IDLE, OPENING, CLOSING, DRAGGING, RECENTS_SETTLING, QUICK_SWITCHING }

    enum Event { OPEN_REQUEST, GESTURE_START_DRAG, CLOSE_RELEASE, RECENTS_SETTLE, QUICK_SWITCH, FORCE_RESET }

    static final class Decision {
        private final int taskId;
        private final boolean accepted;
        private final State state;
        private final long gen;
        private final boolean preserveLeash;
        private final boolean cancelPendingFinish;
        private final boolean restoreAlpha;
        private final boolean resetHomeScale;
        private final List<Integer> cleanupLeashTaskIds;
        private final List<Integer> interruptedTaskIds;
        private final List<Integer> evictedTaskIds;
        private final boolean watchdog;
        private final String reason;

        private Decision(int taskId, boolean accepted, State state, long gen,
                         boolean preserveLeash, boolean cancelPendingFinish,
                         boolean restoreAlpha, boolean resetHomeScale,
                         List<Integer> cleanupLeashTaskIds, List<Integer> interruptedTaskIds,
                         List<Integer> evictedTaskIds, boolean watchdog, String reason) {
            this.taskId = taskId;
            this.accepted = accepted;
            this.state = state;
            this.gen = gen;
            this.preserveLeash = preserveLeash;
            this.cancelPendingFinish = cancelPendingFinish;
            this.restoreAlpha = restoreAlpha;
            this.resetHomeScale = resetHomeScale;
            this.cleanupLeashTaskIds = immutableCopy(cleanupLeashTaskIds);
            this.interruptedTaskIds = immutableCopy(interruptedTaskIds);
            this.evictedTaskIds = immutableCopy(evictedTaskIds);
            this.watchdog = watchdog;
            this.reason = reason;
        }

        private static List<Integer> immutableCopy(List<Integer> src) {
            if (src == null || src.isEmpty()) return Collections.emptyList();
            return Collections.unmodifiableList(new ArrayList<>(src));
        }

        int taskId() { return taskId; }
        boolean accepted() { return accepted; }
        State state() { return state; }
        long gen() { return gen; }
        boolean preserveLeash() { return preserveLeash; }
        boolean cancelPendingFinish() { return cancelPendingFinish; }
        boolean restoreAlpha() { return restoreAlpha; }
        boolean resetHomeScale() { return resetHomeScale; }
        /** Leashes the thin shell must close/release right now (includes evicted/interrupted ids). */
        List<Integer> cleanupLeashTaskIds() { return cleanupLeashTaskIds; }
        /** All CLOSING slots whose close was interrupted by this action (diagnostic signal). */
        List<Integer> interruptedTaskIds() { return interruptedTaskIds; }
        /** Slots evicted due to exceeding maxConcurrentSlots (bounded close required). */
        List<Integer> evictedTaskIds() { return evictedTaskIds; }
        boolean watchdog() { return watchdog; }
        String reason() { return reason; }
        boolean closesLeash() { return !cleanupLeashTaskIds.isEmpty(); }
        boolean closesPrimaryLeash() { return cleanupLeashTaskIds.contains(taskId); }
    }

    private static final class Slot {
        int taskId;
        State state = State.IDLE;
        long gen;
        long anchorMs;
        long orderSeq;
        boolean everUsed;
    }

    private final Map<Integer, Slot> slots = new HashMap<>();
    private final Map<Integer, Long> evictedIdleLastGen = new HashMap<>();
    private final int maxConcurrentSlots;
    private final int maxRetainedIdleSlots;
    private final long orphanTimeoutMs;
    private long orderCounter;
    private long lastNowMs = Long.MIN_VALUE;
    private boolean hasSeenTime;

    TransitionDirectorPolicy() {
        this(DEFAULT_MAX_CONCURRENT_SLOTS, DEFAULT_ORPHAN_TIMEOUT_MS);
    }

    TransitionDirectorPolicy(int maxConcurrentSlots, long orphanTimeoutMs) {
        if (maxConcurrentSlots < 1) {
            throw new IllegalArgumentException("maxConcurrentSlots must be >= 1: " + maxConcurrentSlots);
        }
        if (orphanTimeoutMs <= 0L) {
            throw new IllegalArgumentException("orphanTimeoutMs must be > 0: " + orphanTimeoutMs);
        }
        this.maxConcurrentSlots = maxConcurrentSlots;
        this.maxRetainedIdleSlots = Math.min(1024, Math.max(DEFAULT_MAX_RETAINED_IDLE_SLOTS, maxConcurrentSlots * 16));
        this.orphanTimeoutMs = orphanTimeoutMs;
    }

    synchronized State stateOf(int taskId) {
        Slot s = slots.get(taskId);
        return s == null ? State.IDLE : s.state;
    }

    synchronized long genOf(int taskId) {
        Slot s = slots.get(taskId);
        return s == null ? 0L : s.gen;
    }

    synchronized int retainedSlotCount() {
        return slots.size();
    }

    synchronized int evictedIdleFloorCount() {
        return evictedIdleLastGen.size();
    }

    synchronized int activeSlotCount() {
        int n = 0;
        for (Slot s : slots.values()) {
            if (s.state != State.IDLE) n++;
        }
        return n;
    }

    synchronized boolean hasActiveState(State target) {
        if (target == null) return false;
        for (Slot s : slots.values()) {
            if (s.state == target) return true;
        }
        return false;
    }

    /** Exclusive homeLeash owner: active OPENING always takes precedence over CLOSING/IDLE. */
    synchronized InterruptHandoverPolicy.HomeLeashOwner homeLeashOwner() {
        boolean hasClosing = false;
        for (Slot s : slots.values()) {
            if (s.state == State.OPENING) return InterruptHandoverPolicy.HomeLeashOwner.M3_OPENING;
            if (s.state == State.CLOSING) hasClosing = true;
        }
        return hasClosing
                ? InterruptHandoverPolicy.HomeLeashOwner.M1_CLOSING
                : InterruptHandoverPolicy.HomeLeashOwner.NONE;
    }

    /**
     * Dispatches a semantic transition event. Events that violate source-state rules are rejected
     * with {@code accepted=false} and zero side effects (gen and anchor unchanged).
     */
    synchronized Decision dispatch(Event event, int taskId, long nowMs) {
        if (event == null) throw new IllegalArgumentException("event must not be null");
        long now = clampNow(nowMs);
        Slot s = slotFor(taskId);
        State prev = s.state;

        switch (event) {
            case OPEN_REQUEST:
                if (prev == State.CLOSING) {
                    // Two-way interrupt core: CLOSING -> OPENING in-place retarget.
                    return transition(s, State.OPENING, now,
                            true, true, true, true, null, null, "RETARGET_CLOSE_TO_OPEN");
                }
                if (prev == State.OPENING || prev == State.DRAGGING || prev == State.QUICK_SWITCHING) {
                    return transition(s, State.OPENING, now,
                            true, true, true, true, null, null, "RETARGET_TO_OPEN");
                }
                boolean fromRecents = prev == State.RECENTS_SETTLING;
                Decision open = transition(s, State.OPENING, now,
                        !fromRecents && prev != State.IDLE, true, true, true, null, null,
                        prev == State.IDLE ? "OPEN" : "RECENTS_TO_OPEN");
                return enforceCapacity(taskId, open, now);

            case GESTURE_START_DRAG:
                if (prev == State.DRAGGING || prev == State.RECENTS_SETTLING) {
                    return rejected(s, "DRAG_ALREADY_ACTIVE_OR_RECENTS");
                }
                Decision drag = transition(s, State.DRAGGING, now,
                        true, true, true, true, null, null,
                        prev == State.OPENING ? "OPEN_TO_DRAG_HANDOFF" : "GESTURE_START_DRAG");
                return enforceCapacity(taskId, drag, now);

            case CLOSE_RELEASE:
                if (prev != State.DRAGGING && prev != State.OPENING && prev != State.CLOSING) {
                    return rejected(s, "ILLEGAL_CLOSE_SOURCE");
                }
                boolean wasClosing = prev == State.CLOSING;
                Decision close = transition(s, State.CLOSING, now,
                        true, true, false, false, null, null,
                        wasClosing ? "RETARGET_CLOSE" : "RELEASE_TO_HOME");
                return enforceCapacity(taskId, close, now);

            case RECENTS_SETTLE:
                if (prev != State.DRAGGING) {
                    return rejected(s, "ILLEGAL_RECENTS_SOURCE");
                }
                Decision rec = transition(s, State.RECENTS_SETTLING, now,
                        false, true, true, true, null, null, "DRAG_TO_RECENTS");
                return enforceCapacity(taskId, rec, now);

            case QUICK_SWITCH:
                return doQuickSwitch(s, taskId, now);

            case FORCE_RESET:
                List<Integer> clean = new ArrayList<>();
                if (prev != State.IDLE) clean.add(taskId);
                return transition(s, State.IDLE, now,
                        false, true, true, true, clean, null, "FORCE_RESET");

            default:
                return rejected(s, "UNHANDLED_EVENT");
        }
    }

    /** Native/GNC finish callback carrying the gen token captured when transition started. */
    synchronized Decision finish(int taskId, long gen, long nowMs) {
        long now = clampNow(nowMs);
        Slot s = slots.get(taskId);
        if (s == null || s.state == State.IDLE || s.gen != gen) {
            return staleRejected(taskId, s, "STALE_OR_IDLE_FINISH");
        }
        switch (s.state) {
            case CLOSING:
                // Genuine close completion: Leash may now be released/closed.
                return transition(s, State.IDLE, now,
                        false, true, false, false, singleton(taskId), null, "CLOSE_FINISHED");
            case OPENING:
                // App is now open: keep Leash (never close it on open-finish).
                return transition(s, State.IDLE, now,
                        true, true, false, false, null, null, "OPEN_FINISHED");
            case QUICK_SWITCHING:
                return transition(s, State.IDLE, now,
                        true, true, false, false, null, null, "SWITCH_SETTLED");
            case RECENTS_SETTLING:
                return transition(s, State.IDLE, now,
                        false, true, false, false, null, null, "RECENTS_SETTLED");
            case DRAGGING:
                // Finger still down: touch owns state, not open finish.
                return rejected(s, "DRAG_STILL_ACTIVE");
            default:
                return rejected(s, "UNEXPECTED_FINISH_STATE");
        }
    }

    /** Scheduled short transition timeout runnable carrying its gen token. */
    synchronized Decision timeout(int taskId, long gen, long nowMs) {
        long now = clampNow(nowMs);
        Slot s = slots.get(taskId);
        if (s == null || s.state == State.IDLE || s.gen != gen) {
            return staleRejected(taskId, s, "STALE_OR_IDLE_TIMEOUT");
        }
        switch (s.state) {
            case CLOSING:
                // Missing reply/finish must never leak a close Leash forever.
                return transition(s, State.IDLE, now,
                        false, true, false, false, singleton(taskId), null, "CLOSE_TIMEOUT");
            case OPENING:
                return transition(s, State.IDLE, now,
                        true, true, false, false, null, null, "OPEN_TIMEOUT_SETTLE");
            case QUICK_SWITCHING:
                return transition(s, State.IDLE, now,
                        true, true, false, false, null, null, "SWITCH_TIMEOUT_SETTLE");
            case RECENTS_SETTLING:
                return transition(s, State.IDLE, now,
                        false, true, false, false, null, null, "RECENTS_TIMEOUT_SETTLE");
            case DRAGGING:
                // Short transition timeout never kills an active finger drag; 4s watchdog handles orphans.
                return rejected(s, "DRAG_STILL_ACTIVE");
            default:
                return rejected(s, "UNEXPECTED_TIMEOUT_STATE");
        }
    }

    /**
     * 4-second orphan watchdog sweep. Non-IDLE slots with {@code nowMs - anchorMs >= orphanTimeoutMs}
     * (strict >= so anchor+3999 does not fire and anchor+4000 fires) transition to IDLE, increment
     * gen (invalidating all in-flight callbacks) and request Leash cleanup + home scale reset.
     */
    synchronized List<Decision> tick(long nowMs) {
        long now = clampNow(nowMs);
        List<Integer> expiredIds = new ArrayList<>();
        for (Map.Entry<Integer, Slot> e : slots.entrySet()) {
            Slot s = e.getValue();
            if (s.state != State.IDLE && now - s.anchorMs >= orphanTimeoutMs) {
                expiredIds.add(e.getKey());
            }
        }
        if (expiredIds.isEmpty()) return Collections.emptyList();
        Collections.sort(expiredIds);
        List<Decision> out = new ArrayList<>(expiredIds.size());
        for (Integer id : expiredIds) {
            Slot s = slotFor(id);
            out.add(transition(s, State.IDLE, now,
                    false, true, true, true, singleton(id), null, "ORPHAN_WATCHDOG", true));
        }
        pruneIdleSlots(Integer.MIN_VALUE);
        return Collections.unmodifiableList(out);
    }

    synchronized void resetAll(long nowMs) {
        long now = clampNow(nowMs);
        for (Slot s : slots.values()) {
            if (s.state != State.IDLE || s.everUsed) {
                s.state = State.IDLE;
                s.gen++;
                s.anchorMs = now;
            }
        }
    }

    private Decision doQuickSwitch(Slot target, int taskId, long now) {
        List<Integer> interrupted = new ArrayList<>();
        List<Integer> cleanupOthers = new ArrayList<>();
        List<Integer> toAbort = new ArrayList<>();

        for (Map.Entry<Integer, Slot> e : slots.entrySet()) {
            Slot s = e.getValue();
            if (s.state == State.CLOSING) {
                interrupted.add(e.getKey());
                if (e.getKey() != taskId) {
                    cleanupOthers.add(e.getKey());
                    toAbort.add(e.getKey());
                }
            }
        }
        Collections.sort(interrupted);
        Collections.sort(cleanupOthers);
        Collections.sort(toAbort);

        for (Integer otherId : toAbort) {
            Slot os = slotFor(otherId);
            transition(os, State.IDLE, now,
                    false, true, true, true, null, null, "QUICK_SWITCH_ABORT_OTHER_CLOSE");
        }

        boolean wasTargetClosing = target.state == State.CLOSING;
        boolean preserve = wasTargetClosing
                || target.state == State.OPENING
                || target.state == State.DRAGGING
                || target.state == State.QUICK_SWITCHING;

        List<Integer> ownCleanup = cleanupOthers.isEmpty() ? null : new ArrayList<>(cleanupOthers);
        Decision base = transition(target, State.QUICK_SWITCHING, now,
                preserve, true, true, true, ownCleanup, interrupted,
                interrupted.isEmpty() ? "QUICK_SWITCH" : "QUICK_SWITCH_INTERRUPT_CLOSE");
        return enforceCapacity(taskId, base, now);
    }

    private Decision enforceCapacity(int keepTaskId, Decision primary, long now) {
        int active = activeSlotCount();
        if (active <= maxConcurrentSlots) return primary;

        // Oldest non-IDLE slots first by (anchorMs, orderSeq); never evict keepTaskId here.
        List<Map.Entry<Integer, Slot>> candidates = new ArrayList<>();
        for (Map.Entry<Integer, Slot> e : slots.entrySet()) {
            if (e.getKey() != keepTaskId && e.getValue().state != State.IDLE) {
                candidates.add(e);
            }
        }
        Collections.sort(candidates, (a, b) -> {
            int c = Long.compare(a.getValue().anchorMs, b.getValue().anchorMs);
            if (c != 0) return c;
            return Long.compare(a.getValue().orderSeq, b.getValue().orderSeq);
        });

        List<Integer> evicted = new ArrayList<>();
        List<Integer> evictedCleanup = new ArrayList<>();
        int toEvict = active - maxConcurrentSlots;
        for (int i = 0; i < candidates.size() && evicted.size() < toEvict; i++) {
            Integer id = candidates.get(i).getKey();
            Slot es = slotFor(id);
            transition(es, State.IDLE, now,
                    false, true, true, true, null, null, "CAPACITY_EVICT");
            evicted.add(id);
            evictedCleanup.add(id);
        }
        Collections.sort(evicted);
        Collections.sort(evictedCleanup);

        List<Integer> mergedClean = new ArrayList<>(primary.cleanupLeashTaskIds());
        for (Integer id : evictedCleanup) {
            if (!mergedClean.contains(id)) mergedClean.add(id);
        }
        Collections.sort(mergedClean);

        return new Decision(primary.taskId(), primary.accepted(), primary.state(), primary.gen(),
                primary.preserveLeash(), primary.cancelPendingFinish(), primary.restoreAlpha(),
                primary.resetHomeScale(), mergedClean, primary.interruptedTaskIds(), evicted,
                primary.watchdog(), primary.reason());
    }

    private Decision transition(Slot s, State next, long now,
                                boolean preserveLeash, boolean cancelPendingFinish,
                                boolean restoreAlpha, boolean resetHomeScale,
                                List<Integer> cleanupOverride, List<Integer> interrupted,
                                String reason) {
        return transition(s, next, now, preserveLeash, cancelPendingFinish,
                restoreAlpha, resetHomeScale, cleanupOverride, interrupted, reason, false);
    }

    private Decision transition(Slot s, State next, long now,
                                boolean preserveLeash, boolean cancelPendingFinish,
                                boolean restoreAlpha, boolean resetHomeScale,
                                List<Integer> cleanupOverride, List<Integer> interrupted,
                                String reason, boolean watchdog) {
        s.state = next;
        s.gen++;
        s.anchorMs = now;
        s.everUsed = true;
        return new Decision(s.taskId, true, next, s.gen, preserveLeash, cancelPendingFinish,
                restoreAlpha, resetHomeScale, cleanupOverride, interrupted, null, watchdog, reason);
    }

    private Decision rejected(Slot s, String reason) {
        return new Decision(s.taskId, false, s.state, s.gen,
                false, false, false, false, null, null, null, false, reason);
    }

    private Decision staleRejected(int taskId, Slot s, String reason) {
        return new Decision(taskId, false, s == null ? State.IDLE : s.state,
                s == null ? 0L : s.gen,
                false, false, false, false, null, null, null, false, reason);
    }

    private long clampNow(long nowMs) {
        if (!hasSeenTime || nowMs >= lastNowMs) {
            lastNowMs = nowMs;
            hasSeenTime = true;
        }
        return lastNowMs;
    }

    private Slot slotFor(int taskId) {
        Slot s = slots.get(taskId);
        if (s == null) {
            s = new Slot();
            s.taskId = taskId;
            Long floor = evictedIdleLastGen.get(taskId);
            s.gen = floor != null ? floor.longValue() : 0L;
            s.orderSeq = ++orderCounter;
            slots.put(taskId, s);
        }
        pruneIdleSlots(taskId);
        return s;
    }

    /** Bounded cleanup of historical IDLE slots; never evicts non-IDLE or keepTaskId slots. */
    private void pruneIdleSlots(int keepTaskId) {
        int idleCount = 0;
        for (Slot s : slots.values()) {
            if (s.state == State.IDLE) idleCount++;
        }
        if (idleCount <= maxRetainedIdleSlots && evictedIdleLastGen.size() <= maxRetainedIdleSlots) {
            return;
        }
        if (idleCount > maxRetainedIdleSlots) {
            List<Map.Entry<Integer, Slot>> idleEntries = new ArrayList<>();
            for (Map.Entry<Integer, Slot> e : slots.entrySet()) {
                if (e.getValue().state == State.IDLE && e.getKey() != keepTaskId) {
                    idleEntries.add(e);
                }
            }
            Collections.sort(idleEntries, (a, b) -> {
                int c = Long.compare(a.getValue().orderSeq, b.getValue().orderSeq);
                return c != 0 ? c : Integer.compare(a.getKey(), b.getKey());
            });
            int toRemove = idleCount - maxRetainedIdleSlots;
            for (int i = 0; i < idleEntries.size() && i < toRemove; i++) {
                Map.Entry<Integer, Slot> e = idleEntries.get(i);
                slots.remove(e.getKey());
                Long prevFloor = evictedIdleLastGen.get(e.getKey());
                long g = e.getValue().gen;
                evictedIdleLastGen.put(e.getKey(), prevFloor != null ? Math.max(prevFloor, g) : g);
            }
        }
        if (evictedIdleLastGen.size() > maxRetainedIdleSlots) {
            List<Map.Entry<Integer, Long>> floors = new ArrayList<>(evictedIdleLastGen.entrySet());
            Collections.sort(floors, (a, b) -> Long.compare(a.getValue(), b.getValue()));
            int excess = evictedIdleLastGen.size() - maxRetainedIdleSlots;
            for (int i = 0; i < excess; i++) {
                evictedIdleLastGen.remove(floors.get(i).getKey());
            }
        }
    }

    private static List<Integer> singleton(int id) {
        List<Integer> l = new ArrayList<>(1);
        l.add(id);
        return l;
    }
}
