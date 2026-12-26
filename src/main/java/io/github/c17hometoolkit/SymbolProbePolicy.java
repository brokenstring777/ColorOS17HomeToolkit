package io.github.c17hometoolkit;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Pure-JDK candidate search and safe selection for RuntimeSymbolResolver.
 *
 * <p>Safety contract:
 * <ul>
 *   <li>A candidate is adopted only when the search completes within its class/time budget
 *       AND yields exactly one distinct member name across all rule owners.</li>
 *   <li>Zero candidates returns NOT_FOUND; two or more candidates returns AMBIGUOUS(n).
 *       The prober NEVER guesses the first match, never reads method bytecode string anchors,
 *       and never probes CLASS-only keys by mere interface booleans.</li>
 * </ul>
 */
public final class SymbolProbePolicy {
    public static final String SOURCE_BUILTIN = "BUILTIN";
    public static final String SOURCE_CACHE = "CACHE";
    public static final String SOURCE_PROBE = "PROBE";
    public static final String SOURCE_FAILED = "FAILED";
    public static final String SOURCE_NULL = "NULL";

    public interface Clock {
        long nowMs();
    }

    public static final class Budget {
        private final int maxClasses;
        private final long maxTimeMs;
        private final Clock clock;
        private final long startMs;
        private int visitedClasses;
        private boolean classBudgetHit;
        private boolean timeBudgetHit;

        public Budget(int maxClasses, long maxTimeMs, Clock clock) {
            this.maxClasses = maxClasses;
            this.maxTimeMs = maxTimeMs;
            this.clock = clock;
            this.startMs = clock.nowMs();
        }

        public boolean beforeVisitClass() {
            if (clock.nowMs() - startMs > maxTimeMs) {
                timeBudgetHit = true;
                return false;
            }
            if (visitedClasses >= maxClasses) {
                classBudgetHit = true;
                return false;
            }
            visitedClasses++;
            return true;
        }

        public boolean isExhausted() {
            if (clock.nowMs() - startMs > maxTimeMs) timeBudgetHit = true;
            return classBudgetHit || timeBudgetHit;
        }

        public int visitedClasses() { return visitedClasses; }
    }

    public static final class Choice {
        public final String value;  // non-null only when uniquely and completely proven
        public final String reason; // null when value != null; otherwise NOT_FOUND/AMBIGUOUS(n)/...
        public final int candidateCount;

        Choice(String value, String reason, int candidateCount) {
            this.value = value;
            this.reason = reason;
            this.candidateCount = candidateCount;
        }
    }

    private SymbolProbePolicy() {}

    public static Choice chooseUnique(Collection<String> candidates) {
        int n = candidates == null ? 0 : candidates.size();
        if (n == 0) return new Choice(null, "NOT_FOUND", 0);
        if (n == 1) return new Choice(candidates.iterator().next(), null, 1);
        return new Choice(null, "AMBIGUOUS(" + n + ")", n);
    }

    public static Choice probeKey(String key, Map<String, String> values, ClassLoader loader, Budget budget) {
        return probeKeyWithRules(key, values, loader, budget, SymbolShapePolicy.rulesForKey(key));
    }

    public static Choice probeKeyWithRules(String key, Map<String, String> values, ClassLoader loader,
                                           Budget budget, List<SymbolShapePolicy.Rule> rules) {
        if (rules == null || rules.isEmpty()) return new Choice(null, "NO_RULE", 0);
        boolean hasMemberRule = false;
        for (SymbolShapePolicy.Rule r : rules) {
            if (r != null && (SymbolShapePolicy.KIND_FIELD.equals(r.kind)
                    || SymbolShapePolicy.KIND_METHOD.equals(r.kind))) {
                hasMemberRule = true;
                break;
            }
        }
        if (!hasMemberRule) {
            // CLASS-only rules only constrain existence + interface flag: far too weak to guess top-level classes.
            return new Choice(null, "CLASS_RULE_UNSUPPORTED", 0);
        }

        Set<String> names = new LinkedHashSet<>();
        boolean sawOwner = false;
        for (SymbolShapePolicy.Rule r : rules) {
            if (r == null || (!SymbolShapePolicy.KIND_FIELD.equals(r.kind)
                    && !SymbolShapePolicy.KIND_METHOD.equals(r.kind))) continue;
            List<Class<?>> owners = SymbolShapePolicy.resolveOwners(r.owner, values, loader);
            if (owners.isEmpty()) continue;
            sawOwner = true;
            for (Class<?> owner : owners) {
                Class<?> cur = owner;
                while (cur != null && cur != Object.class) {
                    if (!budget.beforeVisitClass()) {
                        // Partial search can never prove uniqueness.
                        return new Choice(null, "BUDGET_EXCEEDED", 0);
                    }
                    try {
                        if (SymbolShapePolicy.KIND_FIELD.equals(r.kind)) {
                            for (Field f : cur.getDeclaredFields()) {
                                if (SymbolShapePolicy.fieldAccepts(r, f)) names.add(f.getName());
                            }
                        } else {
                            for (Method m : cur.getDeclaredMethods()) {
                                if (SymbolShapePolicy.methodAccepts(r, m, values)) names.add(m.getName());
                            }
                        }
                    } catch (Throwable ignored) {
                        // Skip unreadable member lists on this class.
                    }
                    cur = cur.getSuperclass();
                    if (budget.isExhausted()) {
                        return new Choice(null, "BUDGET_EXCEEDED", 0);
                    }
                }
            }
        }
        if (!sawOwner) return new Choice(null, "OWNER_UNAVAILABLE", 0);
        if (budget.isExhausted()) return new Choice(null, "BUDGET_EXCEEDED", 0);
        return chooseUnique(names);
    }

    /** Fixed-order source count summary; all counts together always equal total symbol key count. */
    public static String summarizeSourceCounts(Map<String, String> sourceByKey) {
        int b = 0, c = 0, p = 0, f = 0, n = 0;
        for (String s : sourceByKey.values()) {
            if (SOURCE_CACHE.equals(s)) c++;
            else if (SOURCE_PROBE.equals(s)) p++;
            else if (SOURCE_FAILED.equals(s)) f++;
            else if (SOURCE_NULL.equals(s)) n++;
            else b++;
        }
        return "BUILTIN:" + b + ",CACHE:" + c + ",PROBE:" + p + ",FAILED:" + f + ",NULL:" + n;
    }
}
