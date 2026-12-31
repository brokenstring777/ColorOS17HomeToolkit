package io.github.c17hometoolkit;

import java.util.List;

public final class TransitionDirectorPolicyTest {
    public static void main(String[] args) {
        TransitionDirectorPolicy d = new TransitionDirectorPolicy();

        // 1. Initial IDLE, parallel multi-open on distinct taskIds.
        check(d.stateOf(101) == TransitionDirectorPolicy.State.IDLE && d.genOf(101) == 0L,
                "unknown task starts IDLE gen=0");
        TransitionDirectorPolicy.Decision o1 = d.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, 101, 1000L);
        check(o1.accepted() && o1.state() == TransitionDirectorPolicy.State.OPENING, "101 opens");
        check(o1.gen() == 1L && d.genOf(101) == 1L, "open gen incremented to 1");
        TransitionDirectorPolicy.Decision o2 = d.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, 202, 1010L);
        check(o2.accepted() && d.stateOf(101) == TransitionDirectorPolicy.State.OPENING
                && d.stateOf(202) == TransitionDirectorPolicy.State.OPENING
                && d.activeSlotCount() == 2, "two distinct tasks simultaneously OPENING (parallel multi-open)");
        // Settle 202 cleanly so it never interferes with 101's watchdog timing assertions below.
        TransitionDirectorPolicy.Decision fin202 = d.finish(202, o2.gen(), 1020L);
        check(fin202.accepted() && fin202.state() == TransitionDirectorPolicy.State.IDLE
                && !fin202.closesLeash(), "202 open finish settles IDLE while keeping open Leash");

        // 2. OPENING -> DRAGGING -> CLOSING handoff, DRAGGING resists finish, valid close finish releases Leash.
        TransitionDirectorPolicy.Decision drag = d.dispatch(
                TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 101, 1100L);
        check(drag.accepted() && drag.state() == TransitionDirectorPolicy.State.DRAGGING
                && drag.preserveLeash() && drag.cancelPendingFinish(), "OPENING->DRAGGING keeps Leash and cancels open finish");
        TransitionDirectorPolicy.Decision duringDragFinish = d.finish(101, drag.gen(), 1150L);
        check(!duringDragFinish.accepted() && d.stateOf(101) == TransitionDirectorPolicy.State.DRAGGING
                && duringDragFinish.cleanupLeashTaskIds().isEmpty(),
                "matching-gen finish during finger drag must not close/replace finger state");

        TransitionDirectorPolicy.Decision close = d.dispatch(
                TransitionDirectorPolicy.Event.CLOSE_RELEASE, 101, 1200L);
        check(close.accepted() && close.state() == TransitionDirectorPolicy.State.CLOSING
                && close.preserveLeash() && close.gen() == drag.gen() + 1L, "DRAGGING->CLOSING");

        // 3. CLOSING -> OPENING in-place retarget: preserve Leash, cancel old finish, restore alpha,
        // gen bump, and late old-gen finish/timeout cannot close the Leash.
        long oldCloseGen = close.gen();
        TransitionDirectorPolicy.Decision retarget = d.dispatch(
                TransitionDirectorPolicy.Event.OPEN_REQUEST, 101, 1230L);
        check(retarget.accepted() && retarget.state() == TransitionDirectorPolicy.State.OPENING, "retarget to OPENING");
        check(retarget.preserveLeash(), "CLOSING->OPENING must preserve Leash (no surface teardown)");
        check(retarget.cancelPendingFinish(), "CLOSING->OPENING cancels previously scheduled finish/timeout");
        check(retarget.restoreAlpha(), "CLOSING->OPENING emits alpha restore signal");
        check(retarget.resetHomeScale(), "CLOSING->OPENING resets home scale shrink");
        check(retarget.gen() > oldCloseGen && retarget.gen() == oldCloseGen + 1L, "gen monotonically incremented");
        check(retarget.cleanupLeashTaskIds().isEmpty() && !retarget.closesLeash(), "retarget never cleans up Leash");

        TransitionDirectorPolicy.Decision lateFinish = d.finish(101, oldCloseGen, 1240L);
        check(!lateFinish.accepted() && lateFinish.cleanupLeashTaskIds().isEmpty()
                && d.stateOf(101) == TransitionDirectorPolicy.State.OPENING
                && d.genOf(101) == retarget.gen(), "late old-gen close finish ignored with zero side effects");
        TransitionDirectorPolicy.Decision lateTimeout = d.timeout(101, oldCloseGen, 1245L);
        check(!lateTimeout.accepted() && d.stateOf(101) == TransitionDirectorPolicy.State.OPENING,
                "late old-gen timeout ignored");

        // Old callback must NOT extend 4s watchdog anchor (anchor stays 1230ms from retarget).
        check(d.tick(1230L + 3999L).isEmpty() && d.stateOf(101) == TransitionDirectorPolicy.State.OPENING,
                "anchor+3999ms watchdog must not fire");
        List<TransitionDirectorPolicy.Decision> wd = d.tick(1230L + 4000L);
        check(wd.size() == 1 && wd.get(0).watchdog() && wd.get(0).taskId() == 101,
                "anchor+4000ms watchdog fires exactly at boundary");
        check(d.stateOf(101) == TransitionDirectorPolicy.State.IDLE
                && d.genOf(101) == retarget.gen() + 1L
                && wd.get(0).cleanupLeashTaskIds().contains(101)
                && wd.get(0).cancelPendingFinish(), "watchdog resets to IDLE, invalidates old gen and cleans Leash");
        check(!d.finish(101, retarget.gen(), 5231L).accepted(), "pre-watchdog gen callback ignored after watchdog");

        // 4. Valid CLOSING finish and CLOSING timeout both complete close cleanly and invalidate duplicate finish.
        d.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, 303, 10_000L);
        d.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 303, 10_100L);
        TransitionDirectorPolicy.Decision c303 = d.dispatch(TransitionDirectorPolicy.Event.CLOSE_RELEASE, 303, 10_200L);
        TransitionDirectorPolicy.Decision fin303 = d.finish(303, c303.gen(), 10_420L);
        check(fin303.accepted() && fin303.state() == TransitionDirectorPolicy.State.IDLE
                && fin303.closesPrimaryLeash() && fin303.cleanupLeashTaskIds().contains(303),
                "matching-gen CLOSING finish closes Leash and settles IDLE");
        check(!d.finish(303, c303.gen(), 10_421L).accepted(), "duplicate close finish with old gen ignored");

        // Close timeout with no reply also prevents stuck Leash.
        d.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, 303, 11_000L);
        d.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 303, 11_050L);
        TransitionDirectorPolicy.Decision c303b = d.dispatch(TransitionDirectorPolicy.Event.CLOSE_RELEASE, 303, 11_100L);
        TransitionDirectorPolicy.Decision tout303 = d.timeout(303, c303b.gen(), 11_600L);
        check(tout303.accepted() && tout303.closesPrimaryLeash()
                && "CLOSE_TIMEOUT".equals(tout303.reason()) && d.stateOf(303) == TransitionDirectorPolicy.State.IDLE,
                "CLOSING timeout closes orphan Leash cleanly");

        // 5. DRAGGING -> RECENTS_SETTLING.
        d.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, 404, 20_000L);
        d.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 404, 20_050L);
        TransitionDirectorPolicy.Decision rec = d.dispatch(
                TransitionDirectorPolicy.Event.RECENTS_SETTLE, 404, 20_400L);
        check(rec.accepted() && rec.state() == TransitionDirectorPolicy.State.RECENTS_SETTLING
                && rec.cancelPendingFinish(), "DRAGGING->RECENTS_SETTLING accepted");
        check(!d.dispatch(TransitionDirectorPolicy.Event.RECENTS_SETTLE, 404, 20_410L).accepted()
                && d.stateOf(404) == TransitionDirectorPolicy.State.RECENTS_SETTLING,
                "RECENTS_SETTLE from non-DRAGGING rejected with zero side effects");
        TransitionDirectorPolicy.Decision recDone = d.finish(404, rec.gen(), 20_650L);
        check(recDone.accepted() && recDone.state() == TransitionDirectorPolicy.State.IDLE
                && !recDone.closesLeash(), "RECENTS_SETTLING finish settles IDLE without closing app Leash");

        // 6. QUICK_SWITCH interrupts CLOSING slots, returns old closing set to clean, and never
        // lets an interrupted close finish tear down a re-used Leash.
        TransitionDirectorPolicy qs = new TransitionDirectorPolicy();
        qs.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, 1, 1000L);
        qs.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 1, 1050L);
        long closeA = qs.dispatch(TransitionDirectorPolicy.Event.CLOSE_RELEASE, 1, 1100L).gen();
        qs.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, 2, 1000L);
        qs.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 2, 1040L);
        long closeB = qs.dispatch(TransitionDirectorPolicy.Event.CLOSE_RELEASE, 2, 1120L).gen();

        // Switch target = 2 (itself CLOSING): 2 reuses Leash in place; 1 (other CLOSING) is aborted & cleaned.
        TransitionDirectorPolicy.Decision sw2 = qs.dispatch(
                TransitionDirectorPolicy.Event.QUICK_SWITCH, 2, 1150L);
        check(sw2.accepted() && sw2.state() == TransitionDirectorPolicy.State.QUICK_SWITCHING
                && sw2.preserveLeash(), "CLOSING target of horizontal switch reuses Leash immediately");
        check(sw2.resetHomeScale() && sw2.cancelPendingFinish() && sw2.restoreAlpha(),
                "switch during CLOSING interrupts close curve and desktop scale and restores alpha");
        check(sw2.interruptedTaskIds().size() == 2 && sw2.interruptedTaskIds().contains(1)
                && sw2.interruptedTaskIds().contains(2), "interruptedTaskIds lists both interrupted CLOSING slots");
        check(sw2.cleanupLeashTaskIds().size() == 1 && sw2.cleanupLeashTaskIds().contains(1)
                && !sw2.cleanupLeashTaskIds().contains(2),
                "cleanupLeashTaskIds cleans other closing Leash(1) but preserves target Leash(2)");
        check(qs.stateOf(1) == TransitionDirectorPolicy.State.IDLE && qs.genOf(1) > closeA,
                "other closing slot 1 reset to IDLE and gen invalidated");
        check(!qs.finish(1, closeA, 1160L).accepted() && !qs.finish(2, closeB, 1161L).accepted(),
                "late close finishes from both interrupted gen tokens are ignored");
        check(qs.stateOf(2) == TransitionDirectorPolicy.State.QUICK_SWITCHING,
                "target 2 stays QUICK_SWITCHING after old close finish arrives");

        // Switch target from IDLE onto a different task that is CLOSING -> preserves target Leash too.
        TransitionDirectorPolicy qs2 = new TransitionDirectorPolicy();
        qs2.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, 10, 1000L);
        qs2.dispatch(TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 10, 1050L);
        long close10 = qs2.dispatch(TransitionDirectorPolicy.Event.CLOSE_RELEASE, 10, 1100L).gen();
        TransitionDirectorPolicy.Decision sw10 = qs2.dispatch(
                TransitionDirectorPolicy.Event.QUICK_SWITCH, 10, 1150L);
        check(sw10.preserveLeash() && !sw10.closesLeash()
                && !sw10.cleanupLeashTaskIds().contains(10), "single CLOSING task self-retarget via swipe keeps its Leash");
        check(!qs2.finish(10, close10, 1200L).accepted(), "its own stale close gen cannot close retained Leash");

        // Fresh IDLE target -> preserveLeash=false (shell acquires switch target surface).
        TransitionDirectorPolicy.Decision freshSw = qs2.dispatch(
                TransitionDirectorPolicy.Event.QUICK_SWITCH, 99, 1300L);
        check(freshSw.accepted() && !freshSw.preserveLeash()
                && freshSw.state() == TransitionDirectorPolicy.State.QUICK_SWITCHING,
                "fresh IDLE target QUICK_SWITCH acquires target surface");

        // 7. 4s watchdog rescues dropped-ACTION_UP DRAGGING too, and short timeout does not.
        TransitionDirectorPolicy wd2 = new TransitionDirectorPolicy();
        TransitionDirectorPolicy.Decision gd = wd2.dispatch(
                TransitionDirectorPolicy.Event.GESTURE_START_DRAG, 7, 5000L);
        check(wd2.tick(8999L).isEmpty(), "watchdog 8999 does not fire");
        check(!wd2.timeout(7, gd.gen(), 9000L).accepted() && wd2.stateOf(7) == TransitionDirectorPolicy.State.DRAGGING,
                "short timeout never kills active finger drag");
        check(wd2.tick(9000L).size() == 1 && wd2.stateOf(7) == TransitionDirectorPolicy.State.IDLE,
                "4s orphan watchdog rescues DRAGGING at exact 4000ms");

        // 8. Concurrency cap (>4 active slots evicts oldest with bounded cleanup).
        TransitionDirectorPolicy cap = new TransitionDirectorPolicy();
        for (int i = 1; i <= 4; i++) {
            cap.dispatch(TransitionDirectorPolicy.Event.OPEN_REQUEST, i, 1000L + i * 10L);
        }
        check(cap.activeSlotCount() == 4, "4 active slots within default cap");
        TransitionDirectorPolicy.Decision fifth = cap.dispatch(
                TransitionDirectorPolicy.Event.OPEN_REQUEST, 5, 1050L);
        check(fifth.evictedTaskIds().size() == 1 && fifth.evictedTaskIds().contains(1),
                "5th concurrent transition evicts oldest task 1");
        check(cap.activeSlotCount() == 4 && cap.stateOf(1) == TransitionDirectorPolicy.State.IDLE
                && cap.stateOf(5) == TransitionDirectorPolicy.State.OPENING,
                "active count stays at cap and tasks 2..5 remain active");
        check(fifth.cleanupLeashTaskIds().contains(1), "evicted slot appears in cleanup list for bounded close");
        check(!cap.finish(1, 1L, 1060L).accepted(), "evicted slot's late finish ignored");

        // 9. Illegal transitions and immutability of Decision lists.
        TransitionDirectorPolicy clean = new TransitionDirectorPolicy();
        TransitionDirectorPolicy.Decision badClose = clean.dispatch(
                TransitionDirectorPolicy.Event.CLOSE_RELEASE, 55, 100L);
        check(!badClose.accepted() && clean.stateOf(55) == TransitionDirectorPolicy.State.IDLE
                && clean.genOf(55) == 0L, "CLOSE_RELEASE from IDLE rejected without gen bump");
        TransitionDirectorPolicy.Decision open55 = clean.dispatch(
                TransitionDirectorPolicy.Event.OPEN_REQUEST, 55, 200L);
        boolean listImmutable = false;
        try { open55.cleanupLeashTaskIds().add(99); } catch (UnsupportedOperationException e) { listImmutable = true; }
        check(listImmutable, "Decision lists are unmodifiable");

        // Constructor validation.
        expectIllegalArg(() -> new TransitionDirectorPolicy(0, 4000L), "zero maxConcurrentSlots");
        expectIllegalArg(() -> new TransitionDirectorPolicy(4, 0L), "zero orphan timeout");

        System.out.println("TransitionDirectorPolicyTest passed");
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
