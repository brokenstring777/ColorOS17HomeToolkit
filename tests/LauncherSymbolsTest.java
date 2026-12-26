package io.github.c17hometoolkit;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

public final class LauncherSymbolsTest {
    public static void main(String[] args) throws Exception {
        LauncherSymbols s1755 = LauncherSymbols.forVersion(LauncherSymbols.V17_5_5);
        LauncherSymbols s1764 = LauncherSymbols.forVersion(LauncherSymbols.V17_6_4);
        LauncherSymbols unknown = LauncherSymbols.forVersion(170070000L);

        check(s1755.isComplete(), "17.5.5 table must be complete");
        check(s1764.isComplete(), "17.6.4 table must be complete");
        check(unknown == null, "forVersion must return null for unrecorded future build (strict exact match)");
        check(LauncherSymbols.priorCandidateFor(170070000L) == s1764, "priorCandidateFor returns explicit newest prior candidate");
        check(LauncherSymbols.forVersion(LauncherSymbols.V17_5_5) == s1755, "forVersion 17.5.5 exact row");
        check(LauncherSymbols.forVersion(LauncherSymbols.V17_6_4) == s1764, "forVersion 17.6.4 exact row");
        check(LauncherSymbols.priorCandidateFor(LauncherSymbols.V17_5_5) == s1755, "priorCandidateFor exact for 17.5.5");
        check(LauncherSymbols.isKnownVersion(LauncherSymbols.V17_5_5), "17.5.5 known");
        check(LauncherSymbols.isKnownVersion(LauncherSymbols.V17_6_4), "17.6.4 known");
        check(!LauncherSymbols.isKnownVersion(170070000L), "future build is unverified");

        checkNoEmptyStrings(s1755);
        checkNoEmptyStrings(s1764);
        check(countNonEmptyStrings(s1764) == 141, "17.6.4 non-empty String count = 141");
        check(countNonEmptyStrings(s1755) > 0, "17.5.5 non-empty String count > 0");

        // Key version-specific deltas recovered from 17.5.5 history vs 17.6.4.
        check("l28".equals(s1755.homeObserverClass) && "h58".equals(s1764.homeObserverClass),
                "homeObserverClass mapping mismatch");
        check("wq7".equals(s1755.stackConfigClass) && "ot7".equals(s1764.stackConfigClass),
                "stackConfigClass mapping mismatch");
        check("bc4".equals(s1755.taskGroupClass) && "id4".equals(s1764.taskGroupClass),
                "taskGroupClass mapping mismatch");
        check("wya".equals(s1755.recentsRemoteTargetClass) && "m2b".equals(s1764.recentsRemoteTargetClass),
                "recentsRemoteTargetClass mapping mismatch");
        check("W2".equals(s1755.fallbackShouldAddStubMethod) && "X2".equals(s1764.fallbackShouldAddStubMethod),
                "fallbackShouldAddStubMethod mapping mismatch");
        check("E2".equals(s1755.fallbackPrepareGestureEndMethod) && "F2".equals(s1764.fallbackPrepareGestureEndMethod),
                "fallbackPrepareGestureEndMethod mapping mismatch");
        check(s1755.fallbackBindGroupsOnSuper && !s1764.fallbackBindGroupsOnSuper,
                "fallbackBindGroupsOnSuper mismatch");
        check(!s1755.recentsGestureEndOnSuper && s1764.recentsGestureEndOnSuper,
                "recentsGestureEndOnSuper mismatch");
        check("k2".equals(s1755.stackPressedField) && "i2".equals(s1764.stackPressedField),
                "stackPressedField mapping mismatch");
        check("a".equals(s1755.predicateCaseField) && s1764.predicateCaseField == null,
                "predicateCaseField mismatch");
        check(s1755.hasDeferredHomeLaunch() && s1764.hasDeferredHomeLaunch(),
                "deferred Home launch availability mismatch");
        check(s1755.hasHomeFactoryOverride() && !s1764.hasHomeFactoryOverride(),
                "home factory override availability mismatch");
        check(s1755.hasLayoutV2Flag() && !s1764.hasLayoutV2Flag(),
                "layout V2 flag availability mismatch");
        check(!s1755.hasTriggerFocus() && s1764.hasTriggerFocus(),
                "trigger focus availability mismatch");
        check(s1755.hasFoldHelper() && !s1764.hasFoldHelper(),
                "fold helper availability mismatch");
        check(s1755.hasPanelReset() && s1764.hasPanelReset(),
                "panel reset availability mismatch");
        check("M2".equals(s1764.fallbackStartHomeMethod) && "s97".equals(s1764.animListenerClass)
                && "hac".equals(s1764.zoomInfoClass) && "L2".equals(s1764.recentsViewResetMethod)
                && "z1".equals(s1764.swipeIsLandscapeField),
                "17.6.4 deferred-home / reset symbol mismatch");

        System.out.println("LauncherSymbolsTest passed");
    }

    private static int countNonEmptyStrings(LauncherSymbols symbols) throws Exception {
        int n = 0;
        for (Field f : LauncherSymbols.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class
                    || "versionLabel".equals(f.getName())) continue;
            Object v = f.get(symbols);
            if (v instanceof String && !((String) v).isEmpty()) n++;
        }
        return n;
    }

    private static void checkNoEmptyStrings(LauncherSymbols symbols) throws Exception {
        for (Field f : LauncherSymbols.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) continue;
            String v = (String) f.get(symbols);
            check(v == null || !v.isEmpty(),
                    symbols.versionLabel + "." + f.getName() + " must be null or non-empty");
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
