package io.github.c17hometoolkit;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class SymbolShapePolicyTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    // Dummy target hierarchy for pure JVM reflection tests
    public static class BaseDummy {
        public int count = 1;
        public boolean check(int a, String b) { return true; }
    }

    public static class Marker {}

    public static void main(String[] args) throws Exception {
        Map<String, String> values = new HashMap<>();
        values.put("customClass", Marker.class.getName());

        // canonicalTypeName handles primitives and multi-dim arrays
        check("int".equals(SymbolShapePolicy.canonicalTypeName(int.class)), "int canonical");
        check("java.lang.String[]".equals(SymbolShapePolicy.canonicalTypeName(String[].class)), "String[] canonical");
        check("int[][]".equals(SymbolShapePolicy.canonicalTypeName(int[][].class)), "int[][] canonical");

        // Pure field matcher
        SymbolShapePolicy.Rule fInt = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_FIELD, "X", false, "int", null, null, false, true);
        check(SymbolShapePolicy.fieldShapeMatches(fInt, "int", false), "int instance field pass");
        check(!SymbolShapePolicy.fieldShapeMatches(fInt, "boolean", false), "boolean rejected for int rule");
        check(!SymbolShapePolicy.fieldShapeMatches(fInt, "int", true), "static rejected for instance rule");

        SymbolShapePolicy.Rule fRef = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_FIELD, "X", false, "ref", null, null, true, true);
        check(SymbolShapePolicy.fieldShapeMatches(fRef, Marker.class.getName(), true), "ref accepts custom object type");
        check(!SymbolShapePolicy.fieldShapeMatches(fRef, "int", true), "ref rejects primitive type");

        // Pure method matcher with @symbol class ref, exact primitive/framework param, wildcard
        SymbolShapePolicy.Rule mRule = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_METHOD, "@customClass", false, null,
                new String[]{Marker.class.getName(), "int", "*"}, "boolean", false, true);
        String[] goodParams = {Marker.class.getName(), "int", "android.graphics.Rect"};
        check(SymbolShapePolicy.methodShapeMatches(mRule, values, goodParams, "boolean", false), "method rule match");
        String[] wrongArity = {Marker.class.getName(), "int"};
        check(!SymbolShapePolicy.methodShapeMatches(mRule, values, wrongArity, "boolean", false), "arity mismatch rejected");
        String[] wrongPrim = {Marker.class.getName(), "boolean", "java.lang.String"};
        check(!SymbolShapePolicy.methodShapeMatches(mRule, values, wrongPrim, "boolean", false), "primitive param mismatch rejected");
        check(!SymbolShapePolicy.methodShapeMatches(mRule, values, goodParams, "void", false), "return type mismatch rejected");
        check(!SymbolShapePolicy.methodShapeMatches(mRule, values, goodParams, "boolean", true), "static flag mismatch rejected");

        // Pure CLASS matcher
        check(SymbolShapePolicy.classShapeMatches(true, false, false), "class exists non-interface");
        check(!SymbolShapePolicy.classShapeMatches(true, true, false), "interface mismatch rejected");
        check(!SymbolShapePolicy.classShapeMatches(false, false, false), "missing class rejected");

        // Reflection end-to-end on local dummy class via custom Rule lists (no Android classes needed)
        String ownerLit = BaseDummy.class.getName();
        SymbolShapePolicy.Rule mCheck = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_METHOD, ownerLit, false, null,
                new String[]{"int", "java.lang.String"}, "boolean", false, false);
        check(SymbolShapePolicy.R_OK.equals(SymbolShapePolicy.checkKeyWithRules(
                "dummyM", "check", values, null, Collections.singletonList(mCheck))), "dummy method end-to-end OK");

        SymbolShapePolicy.Rule wrongOwner = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_METHOD, "com.example.DoesNotExistClass", false, null,
                new String[0], "void", false, true);
        check(SymbolShapePolicy.R_OWNER_UNAVAILABLE.equals(SymbolShapePolicy.checkKeyWithRules(
                "dummyBadOwner", "check", values, null, Collections.singletonList(wrongOwner))),
                "missing owner reported as OWNER_UNAVAILABLE");

        SymbolShapePolicy.Rule badArity = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_METHOD, ownerLit, false, null,
                new String[]{"long", "java.lang.String"}, "boolean", false, false);
        check(SymbolShapePolicy.R_MISMATCH.equals(SymbolShapePolicy.checkKeyWithRules(
                "dummyBadM", "check", values, null, Collections.singletonList(badArity))),
                "wrong param type reported as SHAPE_MISMATCH (even when method name exists)");

        // Inherited field with hier=true vs hier=false
        SymbolShapePolicy.Rule subHierInt = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_FIELD, SubDummy.class.getName(), false, "int", null, null, false, true);
        check(SymbolShapePolicy.R_OK.equals(SymbolShapePolicy.checkKeyWithRules(
                "count", "count", values, null, Collections.singletonList(subHierInt))), "hier=true finds inherited field");
        SymbolShapePolicy.Rule subNoHierInt = new SymbolShapePolicy.Rule(
                SymbolShapePolicy.KIND_FIELD, SubDummy.class.getName(), false, "int", null, null, false, false);
        check(SymbolShapePolicy.R_MISMATCH.equals(SymbolShapePolicy.checkKeyWithRules(
                "count", "count", values, null, Collections.singletonList(subNoHierInt))), "hier=false rejects inherited-only field");

        // Null and no-rule statuses
        check(SymbolShapePolicy.R_NULL.equals(SymbolShapePolicy.checkKey("anything", null, values, null)), "null value is NULL_VALUE");
        check(SymbolShapePolicy.R_NO_RULE.equals(SymbolShapePolicy.checkKey("someUnregisteredKey", "foo", values, null)),
                "unknown key non-null value is NO_RULE");

        // Built-in rule registry sanity: must not attempt loading launcher classes at init
        check(SymbolShapePolicy.rulesForKey("swipeHandlerClass").size() >= 1, "builtin rules registered");
        check(SymbolShapePolicy.declaredStringKeys().size() == 152, "152 declared symbol String keys enumerated");
        SymbolShapePolicy.CheckResult dummyResult = new SymbolShapePolicy.CheckResult();
        dummyResult.record("a", SymbolShapePolicy.R_OK);
        dummyResult.record("b", SymbolShapePolicy.R_MISMATCH);
        dummyResult.record("c", SymbolShapePolicy.R_NULL);
        check(dummyResult.checked == 2 && dummyResult.passed == 1 && dummyResult.failed == 1
                && dummyResult.nullSkipped == 1, "CheckResult counters consistent");
        check(dummyResult.failedPreview(5).contains("b:SHAPE_MISMATCH"), "failedPreview lists failing keys");

        System.out.println("SymbolShapePolicyTest passed");
    }

    public static class SubDummy extends BaseDummy {}

}
