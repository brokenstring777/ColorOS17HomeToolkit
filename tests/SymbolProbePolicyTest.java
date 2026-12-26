package io.github.c17hometoolkit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class SymbolProbePolicyTest {
    private static void check(boolean c, String m) { if (!c) throw new AssertionError(m); }

    public static class TargetOwner {
        public void uniqueKick(boolean b) {}
        public void dupOne(int x) {}
        public void dupTwo(int x) {}
        public int fieldA = 1;
        public int fieldB = 2;
        public boolean flagOnly = true;
    }
    public static class ChildOwner extends TargetOwner {}

    public static void main(String[] args) {
        check("NOT_FOUND".equals(SymbolProbePolicy.chooseUnique(Collections.<String>emptyList()).reason), "0 candidates NOT_FOUND");
        SymbolProbePolicy.Choice one = SymbolProbePolicy.chooseUnique(Collections.singleton("only"));
        check("only".equals(one.value), "1 candidate chosen");
        SymbolProbePolicy.Choice two = SymbolProbePolicy.chooseUnique(Arrays.asList("a", "b"));
        check(two.value == null && "AMBIGUOUS(2)".equals(two.reason), "2 candidates refused");

        SymbolProbePolicy.Budget big = new SymbolProbePolicy.Budget(500, 5000L, new SymbolProbePolicy.Clock() {
            @Override public long nowMs() { return 0L; }
        });
        Map<String, String> vals = new HashMap<>();
        String owner = TargetOwner.class.getName();

        // Unique method on owner (walks hierarchy: also declared on ChildOwner check)
        SymbolShapePolicy.Rule mUnique = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_METHOD, owner, false, null, new String[]{"boolean"}, "void", false, true);
        check("uniqueKick".equals(SymbolProbePolicy.probeKeyWithRules("k", vals, null, big,
                Collections.singletonList(mUnique)).value), "unique method found by shape");

        // Ambiguous two methods same shape (int -> void)
        SymbolShapePolicy.Rule mAmb = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_METHOD, owner, false, null, new String[]{"int"}, "void", false, true);
        SymbolProbePolicy.Choice amb = SymbolProbePolicy.probeKeyWithRules("k", vals, null, big,
                Collections.singletonList(mAmb));
        check(amb.value == null && amb.reason != null && amb.reason.startsWith("AMBIGUOUS("),
                "ambiguous methods refused, got " + amb.reason);

        // Inherited from superclass via ChildOwner
        SymbolProbePolicy.Choice inh = SymbolProbePolicy.probeKeyWithRules("k", vals, null, big,
                Collections.singletonList(new SymbolShapePolicy.Rule(
                        SymbolShapePolicy.KIND_METHOD, ChildOwner.class.getName(), false, null,
                        new String[]{"boolean"}, "void", false, false)));
        check("uniqueKick".equals(inh.value), "prober searches superclass members for uniqueness");

        // Field primitive constraint uniqueness on owner with fieldA/fieldB: two int fields -> ambiguous; boolean -> unique
        SymbolShapePolicy.Rule fBool = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_FIELD, owner, false, "boolean", null, null, false, true);
        check("flagOnly".equals(SymbolProbePolicy.probeKeyWithRules("k", vals, null, big,
                Collections.singletonList(fBool)).value), "boolean field unique");
        SymbolShapePolicy.Rule fInt = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_FIELD, owner, false, "int", null, null, false, true);
        check(SymbolProbePolicy.probeKeyWithRules("k", vals, null, big,
                Collections.singletonList(fInt)).value == null, "two int fields ambiguous");

        // Zero candidates -> NOT_FOUND
        SymbolShapePolicy.Rule zeroM = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_METHOD, owner, false, null, new String[]{"long"}, "void", false, true);
        check("NOT_FOUND".equals(SymbolProbePolicy.probeKeyWithRules("k", vals, null, big,
                Collections.singletonList(zeroM)).reason), "zero candidates reason NOT_FOUND");

        // Budget exhaustion must never return unique even if only 1 match seen so far
        SymbolProbePolicy.Budget tiny = new SymbolProbePolicy.Budget(0, 5000L, new SymbolProbePolicy.Clock() {
            @Override public long nowMs() { return 0L; }
        });
        check("BUDGET_EXCEEDED".equals(SymbolProbePolicy.probeKeyWithRules("k", vals, null, tiny,
                Collections.singletonList(mUnique)).reason), "class budget 0 -> BUDGET_EXCEEDED, never partial guess");

        // Fake clock time budget exceeded
        final long[] fakeNow = {0L};
        SymbolProbePolicy.Clock fakeClock = new SymbolProbePolicy.Clock() {
            @Override public long nowMs() { return fakeNow[0]; }
        };
        SymbolProbePolicy.Budget tb = new SymbolProbePolicy.Budget(500, 100L, fakeClock);
        fakeNow[0] = 250L;
        check("BUDGET_EXCEEDED".equals(SymbolProbePolicy.probeKeyWithRules("k", vals, null, tb,
                Collections.singletonList(mUnique)).reason), "time budget exceeded -> BUDGET_EXCEEDED");

        // Owner unavailable & CLASS-only rule
        SymbolShapePolicy.Rule noOwner = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_METHOD, "com.no.SuchOwner", false, null, new String[0], "void", false, true);
        check("OWNER_UNAVAILABLE".equals(SymbolProbePolicy.probeKeyWithRules("k", vals, null, big,
                Collections.singletonList(noOwner)).reason), "owner unavailable reason");
        SymbolShapePolicy.Rule classOnly = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_CLASS, null, false, null, null, null, false, false);
        check("CLASS_RULE_UNSUPPORTED".equals(SymbolProbePolicy.probeKeyWithRules("k", vals, null, big,
                Collections.singletonList(classOnly)).reason), "class-only rule unsupported by pure prober");

        Map<String, String> src = new HashMap<>();
        src.put("a", SymbolProbePolicy.SOURCE_BUILTIN);
        src.put("b", SymbolProbePolicy.SOURCE_PROBE);
        src.put("c", SymbolProbePolicy.SOURCE_FAILED);
        src.put("d", SymbolProbePolicy.SOURCE_NULL);
        check("BUILTIN:1,CACHE:0,PROBE:1,FAILED:1,NULL:1".equals(SymbolProbePolicy.summarizeSourceCounts(src)),
                "source counts summary format");

        System.out.println("SymbolProbePolicyTest passed");
    }
}
