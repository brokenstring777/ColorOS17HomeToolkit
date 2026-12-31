package io.github.c17hometoolkit;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class TransitionDirectorIdleEvictionTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        TransitionDirectorPolicy d = new TransitionDirectorPolicy(4, 4000L);

        // 1. Thousands of taskIds completing CLOSE_DRAG -> finish must leave bounded IDLE slots.
        Map<Integer, Long> lastGenByTask = new HashMap<>();
        for (int i = 1; i <= 5000; i++) {
            TransitionDirectorPolicy.Decision drag = d.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, i, 1000L + i);
            check(drag.accepted(), "drag accepted for task " + i);
            TransitionDirectorPolicy.Decision close = d.dispatch(TransitionDirectorPolicy.Event.CLOSE_RELEASE, i, 1010L + i);
            check(close.accepted() && close.state() == TransitionDirectorPolicy.State.CLOSING, "close accepted");
            TransitionDirectorPolicy.Decision fin = d.finish(i, close.gen(), 1100L + i);
            check(fin.accepted() && fin.state() == TransitionDirectorPolicy.State.IDLE, "close finish accepted to IDLE");
            lastGenByTask.put(i, fin.gen());
            check(d.activeSlotCount() == 0, "no active slots after close finish");
        }
        check(d.retainedSlotCount() <= TransitionDirectorPolicy.DEFAULT_MAX_RETAINED_IDLE_SLOTS,
                "retained IDLE slots bounded <= 64 after 5000 tasks, actual=" + d.retainedSlotCount());
        check(d.evictedIdleFloorCount() <= TransitionDirectorPolicy.DEFAULT_MAX_RETAINED_IDLE_SLOTS,
                "evicted gen floor map bounded <= 64, actual=" + d.evictedIdleFloorCount());

        // 2. stateOf/genOf on recycled IDLE slots still return IDLE / 0L (public observation unchanged).
        for (int i = 1; i <= 5000; i++) {
            check(d.stateOf(i) == TransitionDirectorPolicy.State.IDLE, "evicted task reports IDLE: " + i);
        }

        // 3. Evicted task with retained gen floor cannot reuse old gen when recreated; finish with stale gen rejected.
        // Task 5000 was the most recent one; check its retained slot still has monotonic gen or if evicted recreate > old.
        TransitionDirectorPolicy d2 = new TransitionDirectorPolicy(4, 4000L);
        for (int i = 1; i <= 70; i++) {
            d2.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, i, 1000L + i);
            TransitionDirectorPolicy.Decision c = d2.dispatch(TransitionDirectorPolicy.Event.CLOSE_RELEASE, i, 1005L + i);
            d2.finish(i, c.gen(), 1020L + i);
        }
        // Task 1 is definitely evicted. Its last gen before eviction is 3 (drag 1, close 2, finish 3).
        long preEvictGen = d2.genOf(1);
        TransitionDirectorPolicy.Decision recreate = d2.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 1, 2000L);
        check(recreate.accepted() && recreate.gen() > preEvictGen,
                "recreated evicted task gen strictly > pre-eviction gen (pre=" + preEvictGen + ", new=" + recreate.gen() + ")");
        TransitionDirectorPolicy.Decision staleFin = d2.finish(1, preEvictGen, 2010L);
        check(!staleFin.accepted() && d2.stateOf(1) == TransitionDirectorPolicy.State.DRAGGING,
                "stale gen from pre-eviction callback cannot close recreated session");
        TransitionDirectorPolicy.Decision closeAgain = d2.dispatch(TransitionDirectorPolicy.Event.CLOSE_RELEASE, 1, 2020L);
        d2.finish(1, closeAgain.gen(), 2030L);

        // 4. Non-IDLE slots are NEVER evicted by IDLE pruning even under thousands of IDLE completions.
        TransitionDirectorPolicy d3 = new TransitionDirectorPolicy(16, 4000L);
        int[] activeIds = {9001, 9002, 9003, 9004};
        for (int id : activeIds) {
            d3.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, id, 10L);
        }
        for (int i = 1; i <= 2000; i++) {
            int tid = 20000 + i;
            d3.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, tid, 100L + i);
            TransitionDirectorPolicy.Decision c = d3.dispatch(TransitionDirectorPolicy.Event.CLOSE_RELEASE, tid, 110L + i);
            d3.finish(tid, c.gen(), 120L + i);
        }
        check(d3.activeSlotCount() == 4, "only the 4 permanent DRAGGING slots remain active, got " + d3.activeSlotCount());
        for (int id : activeIds) {
            check(d3.stateOf(id) == TransitionDirectorPolicy.State.DRAGGING,
                    "non-IDLE slot must never be evicted by IDLE pruning: " + id + " state=" + d3.stateOf(id));
        }
        int expectedIdleCapD3 = Math.min(1024, Math.max(d3.DEFAULT_MAX_RETAINED_IDLE_SLOTS, 16 * 16));
        check(d3.retainedSlotCount() <= expectedIdleCapD3 + 4,
                "total retained bounded by IDLE cap (" + expectedIdleCapD3 + ") + active slots (4), got " + d3.retainedSlotCount());

        // 5. tick() 4000ms orphan watchdog still exact after IDLE pruning (anchor+3999 no, anchor+4000 yes).
        TransitionDirectorPolicy d4 = new TransitionDirectorPolicy(4, 4000L);
        for (int i = 1; i <= 100; i++) {
            d4.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, i * 10, 500L);
        }
        TransitionDirectorPolicy.Decision openW = d4.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, 99999, 10_000L);
        check(openW.accepted(), "open at 10000 accepted");
        List<TransitionDirectorPolicy.Decision> early = d4.tick(13_999L);
        boolean firedEarly99999 = false;
        for (TransitionDirectorPolicy.Decision dec : early) if (dec.taskId() == 99999) firedEarly99999 = true;
        check(!firedEarly99999 && d4.stateOf(99999) == TransitionDirectorPolicy.State.OPENING,
                "watchdog must not fire for task 99999 at 3999ms");
        List<TransitionDirectorPolicy.Decision> exact = d4.tick(14_000L);
        boolean fired99999 = false;
        for (TransitionDirectorPolicy.Decision dec : exact) {
            if (dec.taskId() == 99999 && dec.watchdog() && dec.state() == TransitionDirectorPolicy.State.IDLE
                    && dec.resetHomeScale()) {
                fired99999 = true;
            }
        }
        check(fired99999, "orphan watchdog fires at exact 4000ms with resetHomeScale=true");

        // 6. Clock non-monotonic clamp preserved (tick with past timestamp clamped to lastNowMs).
        long genBeforeClamp = d4.genOf(88888);
        d4.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 88888, 20_000L);
        long g20k = d4.genOf(88888);
        check(g20k > genBeforeClamp, "gen increments after clamped dispatch");
        d4.tick(5_000L); // should clamp internally to 20_000L and NOT watchdog 88888
        check(d4.stateOf(88888) == TransitionDirectorPolicy.State.DRAGGING, "clamped past tick does not trigger watchdog");

        System.out.println("TransitionDirectorIdleEvictionTest passed");
    }
}
