package io.github.c17hometoolkit;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-JDK structural shape rules and reflection checker for LauncherSymbols values.
 *
 * <p>Rules are derived from the module's own reflection lookup sites and verified offline against the
 * real OplusLauncher 17.6.4 DEX (141/141 non-null keys pass). Each key may have several alternative
 * rules (different call sites/overloads); a key passes if at least one alternative matches.
 *
 * <p>All class loading uses {@code Class.forName(name, false, loader)} so &lt;clinit&gt; is never run.
 * Null/empty symbol values are treated as optional-unprobed ({@code NULL_VALUE}) and never fail a check.
 * Pure decision helpers are unit-testable on a host JVM without Android classes.
 */
public final class SymbolShapePolicy {
    public static final String KIND_CLASS = "CLASS";
    public static final String KIND_FIELD = "FIELD";
    public static final String KIND_METHOD = "METHOD";

    public static final String R_OK = "OK";
    public static final String R_NULL = "NULL_VALUE";
    public static final String R_NO_RULE = "NO_RULE";
    public static final String R_CLASS_MISSING = "CLASS_MISSING";
    public static final String R_OWNER_UNAVAILABLE = "OWNER_UNAVAILABLE";
    public static final String R_MISMATCH = "SHAPE_MISMATCH";

    private static final Map<String, List<Rule>> RULES = new LinkedHashMap<>();
    private static final List<String> ALL_DECLARED_STRING_KEYS = new ArrayList<>();

    public static final class Rule {
        public final String kind;
        public final String owner;      // null for CLASS; "@symbolKey" or "^@symbolKey" or literal class name
        public final boolean iface;     // CLASS only
        public final String ftype;      // FIELD only: primitive name, exact class name, "ref" or "*"
        public final String[] params;   // METHOD only: canonical name, "@symbolKey" or "*"
        public final String ret;        // METHOD only: canonical name or "*"
        public final boolean isStatic;
        public final boolean hier;      // search superclass chain as well

        Rule(String kind, String owner, boolean iface, String ftype, String[] params,
                     String ret, boolean isStatic, boolean hier) {
            this.kind = kind;
            this.owner = owner;
            this.iface = iface;
            this.ftype = ftype;
            this.params = params;
            this.ret = ret;
            this.isStatic = isStatic;
            this.hier = hier;
        }
    }

    public static final class CheckResult {
        public int checked;      // non-null keys evaluated (passed + failed)
        public int passed;
        public int failed;
        public int nullSkipped;
        public int noRuleSkipped;
        public final Map<String, String> failedReasons = new LinkedHashMap<>();
        public final Map<String, String> statusByKey = new LinkedHashMap<>();

        public void record(String key, String status) {
            statusByKey.put(key, status);
            if (R_OK.equals(status)) {
                checked++; passed++;
            } else if (R_NULL.equals(status)) {
                nullSkipped++;
            } else if (R_NO_RULE.equals(status)) {
                noRuleSkipped++;
            } else {
                checked++; failed++;
                failedReasons.put(key, status);
            }
        }

        public String shortSummary() {
            return passed + "/" + checked + " 通过, 空值跳过 " + nullSkipped + ", 失败 " + failed;
        }

        public String failedPreview(int max) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : failedReasons.entrySet()) {
                if (sb.length() > 0) sb.append(",");
                sb.append(e.getKey()).append(":").append(e.getValue());
                if (max > 0 && failedReasons.size() > 0 && countChars(sb, ',') >= max) {
                    sb.append("...");
                    break;
                }
            }
            return sb.toString();
        }

        private static int countChars(CharSequence s, char c) {
            int n = 0;
            for (int i = 0; i < s.length(); i++) if (s.charAt(i) == c) n++;
            return n;
        }
    }

    static {
        // Initialize declared String key order from LauncherSymbols field metadata without touching values.
        for (Field f : LauncherSymbols.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class
                    || "versionLabel".equals(f.getName())) continue;
            ALL_DECLARED_STRING_KEYS.add(f.getName());
        }
        addClass("swipeHandlerClass", false);
        addClass("swipeBaseClass", false);
        addField("swipeActivityInterfaceField", "^@swipeHandlerClass", "ref", false, true);
        addField("swipeActivityField", "^@swipeHandlerClass", "ref", false, true);
        addClass("recentsViewBaseClass", false);
        addClass("fallbackSwipeClass", false);
        addClass("homeObserverClass", false);
        addClass("remoteTargetClass", false);
        addClass("deviceStateClass", false);
        addClass("rotHelperClass", false);
        addClass("recentsStateClass", false);
        addClass("recentsStateDefaultField", false);
        addField("recentsStateDefaultField", "@recentsStateClass", "ref", true, true);
        addClass("recentsStateHomeField", false);
        addField("recentsStateHomeField", "@recentsStateClass", "ref", true, true);
        addField("fallbackRecentsFieldOnSwipe", "^@swipeHandlerClass", "ref", false, true);
        addField("fallbackRecentsFieldOnSwipe", "@swipeHandlerClass", "ref", false, true);
        addMethod("recentsGestureEndMethod", "^com.android.quickstep.fallback.FallbackRecentsView", new String[0], "void", false, false);
        addClass("predicateClass", false);
        addClass("predicateTargetField", false);
        addField("predicateTargetField", "@predicateClass", "ref", false, true);
        addClass("triggerPanelField", false);
        addField("triggerPanelField", "@swipeHandlerClass", "ref", false, true);
        addClass("multiPanelFlagField", false);
        addField("multiPanelFlagField", "@swipeHandlerClass", "boolean", false, true);
        addClass("triggerSelectedTypeField", false);
        addField("triggerSelectedTypeField", "@swipeHandlerClass", "int", false, true);
        addClass("triggerListenerClass", false);
        addClass("triggerListenerHandlerField", false);
        addField("triggerListenerHandlerField", "@triggerListenerClass", "ref", false, true);
        addClass("triggerListenerTypeField", false);
        addField("triggerListenerTypeField", "@triggerListenerClass", "int", false, true);
        addClass("triggerFocusRecentsBaseClass", false);
        addClass("resetTriggerPanelMethod", false);
        addMethod("resetTriggerPanelMethod", "@swipeHandlerClass", new String[0], "void", false, false);
        addClass("surfacePropertiesClass", false);
        addClass("surfaceShowMethod", false);
        addMethod("surfaceShowMethod", "@surfacePropertiesClass", new String[0], "void", false, false);
        addMethod("homeTransformMethod", "@fallbackSwipeClass", new String[]{"@surfacePropertiesClass", "@remoteTargetClass", "float", "float"}, "void", false, false);
        addClass("endRunningAnimMethod", false);
        addMethod("endRunningAnimMethod", "@swipeHandlerClass", new String[]{"boolean"}, "void", false, false);
        addClass("finishToHomeMethod", false);
        addMethod("finishToHomeMethod", "@swipeHandlerClass", new String[0], "void", false, false);
        addClass("rectTransformHelperClass", false);
        addClass("rectTransformAnimTypeField", false);
        addField("rectTransformAnimTypeField", "@rectTransformHelperClass", "ref", false, true);
        addClass("rectTransformIsAppTargetMethod", false);
        addMethod("rectTransformIsAppTargetMethod", "@rectTransformHelperClass", new String[]{"int", "@remoteTargetClass"}, "boolean", false, true);
        addClass("remoteTargetActivityTypeField", false);
        addField("remoteTargetActivityTypeField", "@remoteTargetClass", "int", false, true);
        addClass("homeObserverIsOtherDeskMethod", false);
        addMethod("homeObserverIsOtherDeskMethod", "@homeObserverClass", new String[0], "boolean", true, false);
        addClass("swipeToHomeEnumClass", false);
        addField("swipeToHomeEnumField", "@swipeToHomeEnumClass", "ref", true, true);
        addClass("stateCallbackClass", false);
        addClass("stateCallbackRawField", false);
        addField("stateCallbackRawField", "@stateCallbackClass", "int", false, true);
        addClass("stateCallbackSetMethod", false);
        addMethod("stateCallbackSetMethod", "@stateCallbackClass", new String[]{"int"}, "void", false, false);
        addClass("swipeStateCallbackField", false);
        addField("swipeStateCallbackField", "^@swipeHandlerClass", "ref", false, true);
        addField("swipeRecentsControllerField", "^@swipeHandlerClass", "ref", false, true);
        addField("swipeActivityInitField", "^@swipeHandlerClass", "ref", false, true);
        addClass("swipeUiStatesField", false);
        addField("swipeUiStatesField", "^@swipeHandlerClass", "int", true, true);
        addClass("swipeInvalidatedField", false);
        addField("swipeInvalidatedField", "^@swipeHandlerClass", "int", true, true);
        addClass("swipeResetListenersMethod", false);
        addMethod("swipeResetListenersMethod", "^@swipeHandlerClass", new String[0], "void", false, false);
        addMethod("swipeInitStatesMethod", "^@swipeHandlerClass", new String[0], "void", false, false);
        addClass("lifecycleOwnerField", false);
        addField("lifecycleOwnerField", "com.android.quickstep.AbsSwipeUpHandler$1", "ref", false, true);
        addClass("taskAnimManagerClass", false);
        addClass("amwClass", false);
        addClass("amwInstanceField", false);
        addField("amwInstanceField", "@amwClass", "ref", true, true);
        addClass("amwGetRunningTaskMethod", false);
        addMethod("amwGetRunningTaskMethod", "@amwClass", new String[]{"boolean"}, "*", false, false);
        addClass("tisObserverField", false);
        addField("tisObserverField", "^com.android.quickstep.TouchInteractionService", "ref", false, true);
        addClass("homeObserverSameField", false);
        addField("homeObserverSameField", "@homeObserverClass", "boolean", false, true);
        addClass("homeObserverIntentField", false);
        addField("homeObserverIntentField", "@homeObserverClass", "android.content.Intent", false, true);
        addClass("tisGetDeviceStateMethod", false);
        addMethod("tisGetDeviceStateMethod", "^com.android.quickstep.TouchInteractionService", new String[0], "*", false, false);
        addClass("deviceIsButtonNavMethod", false);
        addMethod("deviceIsButtonNavMethod", "@deviceStateClass", new String[0], "boolean", false, false);
        addClass("tisGetTaskAnimMgrMethod", false);
        addMethod("tisGetTaskAnimMgrMethod", "^com.android.quickstep.TouchInteractionService", new String[0], "*", false, false);
        addClass("taskAnimRunningMethod", false);
        addMethod("taskAnimRunningMethod", "@taskAnimManagerClass", new String[0], "boolean", false, false);
        addMethod("tisSimulateUpSlideMethod", "^com.android.quickstep.TouchInteractionService", new String[]{"boolean"}, "void", false, true);
        addMethod("swipeAnimateMethod", "@swipeHandlerClass", new String[]{"float", "float", "long", "android.view.animation.Interpolator", "*", "android.graphics.PointF", "boolean", "boolean"}, "void", false, false);
        addClass("fallbackTaskAppearedMethod", false);
        addMethod("fallbackTaskAppearedMethod", "@fallbackSwipeClass", new String[]{"*"}, "boolean", false, false);
        addClass("logicDeviceField", false);
        addField("logicDeviceField", "^^@swipeHandlerClass", "ref", false, true);
        addClass("deviceIsGesturalMethod", false);
        addMethod("deviceIsGesturalMethod", "@deviceStateClass", new String[0], "boolean", false, false);
        addClass("deviceRotHelperField", false);
        addField("deviceRotHelperField", "@deviceStateClass", "ref", false, true);
        addClass("rotHelperActiveRotMethod", false);
        addMethod("rotHelperActiveRotMethod", "@rotHelperClass", new String[0], "int", false, false);
        addClass("rotHelperDisplayRotField", false);
        addField("rotHelperDisplayRotField", "@rotHelperClass", "int", false, true);
        addClass("swipeIsLandscapeField", false);
        addField("swipeIsLandscapeField", "@swipeHandlerClass", "boolean", false, true);
        addField("fallbackPendingHomeFactoryField", "@fallbackSwipeClass", "ref", false, true);
        addClass("swipeParallelAnimField", false);
        addField("swipeParallelAnimField", "^@swipeHandlerClass", "android.animation.Animator", false, true);
        addClass("selectedFlagClass", false);
        addClass("selectedFlagField", false);
        addClass("homeFactoryClass", false);
        addClass("recentsActivityInterfaceClass", false);
        addClass("baseActivityInterfaceClass", false);
        addClass("orientedStateClass", false);
        addClass("recentsInterfaceInstanceField", false);
        addField("recentsInterfaceInstanceField", "@recentsActivityInterfaceClass", "ref", true, true);
        addClass("virtualRotationField", false);
        addField("virtualRotationField", "@baseActivityInterfaceClass", "boolean", false, true);
        addClass("recentsViewActivityOwnerClass", false);
        addClass("recentsViewActivityField", false);
        addField("recentsViewActivityField", "@recentsViewActivityOwnerClass", "ref", false, true);
        addMethod("recentsViewResetMethod", "@recentsViewBaseClass", new String[0], "void", false, true);
        addField("panelAlreadyResetField", "com.oplus.quickstep.rapidreaction.widget.MultiTriggerPanelView", "boolean", false, true);
        addClass("panelResetMethod", false);
        addMethod("panelResetMethod", "com.oplus.quickstep.rapidreaction.widget.MultiTriggerPanelView", new String[0], "void", false, false);
        addClass("logicContextField", false);
        addField("logicContextField", "^^@swipeHandlerClass", "android.content.Context", false, true);
        addClass("logicGestureStateField", false);
        addField("logicGestureStateField", "^^@swipeHandlerClass", "ref", false, true);
        addClass("gestureStateClass", false);
        addClass("gestureStateHomeIntentField", false);
        addField("gestureStateHomeIntentField", "@gestureStateClass", "android.content.Intent", false, true);
        addClass("zoomInfoClass", false);
        addClass("animListenerClass", false);
        addClass("animListenerHandlerField", false);
        addField("animListenerHandlerField", "@animListenerClass", "ref", false, true);
        addMethod("fallbackStartHomeMethod", "@fallbackSwipeClass", new String[]{"@homeFactoryClass", "@remoteTargetClass"}, "void", false, false);
        addClass("swipeFinishZoomMethod", false);
        addMethod("swipeFinishZoomMethod", "@swipeHandlerClass", new String[]{"@zoomInfoClass", "java.lang.Runnable"}, "void", false, false);
        addClass("homeObserverRefreshMethod", false);
        addMethod("homeObserverRefreshMethod", "@homeObserverClass", new String[0], "void", false, false);
        addClass("homeObserverCurrentMethod", false);
        addMethod("homeObserverCurrentMethod", "@homeObserverClass", new String[0], "*", true, false);
        addClass("stackConfigClass", false);
        addClass("stackCapabilityMethod", false);
        addMethod("stackCapabilityMethod", "@stackConfigClass", new String[0], "boolean", true, false);
        addClass("taskGroupClass", false);
        addClass("recentsRemoteTargetClass", false);
        addClass("taskGroupFirstField", false);
        addField("taskGroupFirstField", "@taskGroupClass", "ref", false, true);
        addClass("taskGroupSecondField", false);
        addField("taskGroupSecondField", "@taskGroupClass", "ref", false, true);
        addField("fallbackHomeTaskField", "com.android.quickstep.fallback.FallbackRecentsView", "ref", false, true);
        addClass("gestureEndRecentsField", false);
        addField("gestureEndRecentsField", "com.android.quickstep.GestureState$GestureEndTarget", "ref", true, true);
        addMethod("fallbackBindGroupsMethod", "^com.android.quickstep.fallback.FallbackRecentsView", new String[]{"java.util.ArrayList"}, "void", false, false);
        addMethod("fallbackBindGroupsMethod", "com.android.quickstep.fallback.FallbackRecentsView", new String[]{"java.util.ArrayList"}, "void", false, false);
        addMethod("fallbackShouldAddStubMethod", "com.android.quickstep.fallback.FallbackRecentsView", new String[]{"*"}, "boolean", false, false);
        addMethod("fallbackPrepareGestureEndMethod", "com.android.quickstep.fallback.FallbackRecentsView", new String[]{"android.animation.AnimatorSet", "*", "*"}, "void", false, false);
        addClass("recentsStateControllerClass", false);
        addClass("layoutManagerClass", false);
        addClass("layoutMergeClass", false);
        addClass("layoutSetActivePresetMethod", false);
        addMethod("layoutSetActivePresetMethod", "@layoutManagerClass", new String[]{"*"}, "void", false, false);
        addClass("layoutActivePresetField", false);
        addField("layoutActivePresetField", "@layoutManagerClass", "ref", false, true);
        addClass("layoutAppliedPresetField", false);
        addField("layoutAppliedPresetField", "@layoutManagerClass", "ref", false, true);
        addClass("layoutRuntimeStateField", false);
        addField("layoutRuntimeStateField", "@layoutManagerClass", "ref", false, true);
        addClass("layoutActiveMergeField", false);
        addField("layoutActiveMergeField", "@layoutManagerClass", "ref", false, true);
        addClass("layoutMergeTargetField", false);
        addField("layoutMergeTargetField", "@layoutMergeClass", "ref", false, true);
        addClass("layoutStateControllerViewField", false);
        addField("layoutStateControllerViewField", "@recentsStateControllerClass", "ref", false, true);
        addClass("layoutStackPresetField", false);
        addField("layoutStackPresetField", "com.oplus.quickstep.v2.layouteffect.LayoutEffectEngineManager$ActivePreset", "ref", true, true);
        addClass("layoutIdleRuntimeField", false);
        addField("layoutIdleRuntimeField", "com.oplus.quickstep.v2.layouteffect.LayoutEffectEngineManager$RuntimeState", "ref", true, true);
        addClass("layoutStackedSettingMethod", false);
        addMethod("layoutStackedSettingMethod", "com.oplus.quickstep.common.settingsvalue.a", new String[0], "boolean", true, false);
        addClass("taskOrientedStateClass", false);
        addMethod("taskBindMethod", "com.android.quickstep.views.a", new String[]{"*", "@taskOrientedStateClass"}, "void", false, false);
        addMethod("taskViewResetMethod", "com.android.quickstep.views.OplusStackTaskView", new String[0], "void", false, false);
        addClass("stackLaunchAnimField", false);
        addField("stackLaunchAnimField", "com.android.quickstep.views.OplusStackTaskView", "boolean", false, true);
        addClass("stackAdjacentAnimField", false);
        addField("stackAdjacentAnimField", "com.android.quickstep.views.OplusStackTaskView", "boolean", false, true);
        addClass("stackPressedField", false);
        addField("stackPressedField", "com.android.quickstep.views.OplusStackTaskView", "boolean", false, true);
        addClass("oplusTaskLaunchAnimField", false);
        addField("oplusTaskLaunchAnimField", "com.android.quickstep.views.a", "boolean", false, true);
        addField("oplusTaskAdjacentAnimField", "com.android.quickstep.views.a", "boolean", false, true);
        addField("taskSnapshotScaleField", "com.android.quickstep.views.c", "float", false, true);
        addField("taskActivityField", "com.android.quickstep.views.c", "ref", false, true);
        addClass("thumbOwnerField", false);
        addField("thumbOwnerField", "^com.android.quickstep.views.OplusTaskThumbnailViewImpl", "ref", false, true);
        addField("thumbTaskField", "^com.android.quickstep.views.OplusTaskThumbnailViewImpl", "ref", false, true);
        addClass("thumbHelperField", false);
        addField("thumbHelperField", "^com.android.quickstep.views.OplusTaskThumbnailViewImpl", "ref", false, true);
        addField("thumbSkipFloatDrawField", "^com.android.quickstep.views.OplusTaskThumbnailViewImpl", "boolean", false, true);
        addField("thumbDataField", "^com.android.quickstep.views.OplusTaskThumbnailViewImpl", "ref", false, true);
        addClass("thumbDataInsetsField", false);
        addClass("thumbHelperMatrixField", false);
        addClass("thumbHelperExtField", false);
        addClass("thumbPositionMethod", false);
        addClass("thumbClipTopField", false);
        addClass("thumbClipSideField", false);
        addClass("thumbClipScaleField", false);
        addClass("thumbRefreshMethod", false);
        addMethod("thumbRefreshMethod", "com.android.quickstep.views.OplusTaskThumbnailViewImpl", new String[0], "void", false, false);
    }

    private SymbolShapePolicy() {}

    private static void addClass(String key, boolean iface) {
        ruleList(key).add(new Rule(KIND_CLASS, null, iface, null, null, null, false, false));
    }

    private static void addField(String key, String owner, String ftype, boolean isStatic, boolean hier) {
        ruleList(key).add(new Rule(KIND_FIELD, owner, false, ftype, null, null, isStatic, hier));
    }

    private static void addMethod(String key, String owner, String[] params, String ret, boolean isStatic, boolean hier) {
        ruleList(key).add(new Rule(KIND_METHOD, owner, false, null, params, ret, isStatic, hier));
    }

    private static List<Rule> ruleList(String key) {
        List<Rule> list = RULES.get(key);
        if (list == null) {
            list = new ArrayList<>();
            RULES.put(key, list);
        }
        return list;
    }

    public static List<Rule> rulesForKey(String key) {
        List<Rule> l = RULES.get(key);
        return l == null ? Collections.<Rule>emptyList() : Collections.unmodifiableList(l);
    }

    public static Map<String, List<Rule>> allRules() {
        Map<String, List<Rule>> copy = new LinkedHashMap<>();
        for (Map.Entry<String, List<Rule>> e : RULES.entrySet()) {
            copy.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
        }
        return Collections.unmodifiableMap(copy);
    }

    public static List<String> declaredStringKeys() {
        return Collections.unmodifiableList(ALL_DECLARED_STRING_KEYS);
    }

    /** Snapshot of non-static symbol String fields (excluding versionLabel). */
    public static Map<String, String> valuesMap(LauncherSymbols symbols) {
        Map<String, String> m = new LinkedHashMap<>();
        if (symbols == null) return m;
        for (Field f : LauncherSymbols.class.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class
                    || "versionLabel".equals(f.getName())) continue;
            try {
                f.setAccessible(true);
                Object v = f.get(symbols);
                m.put(f.getName(), v instanceof String ? (String) v : null);
            } catch (Throwable ignored) {
                m.put(f.getName(), null);
            }
        }
        return m;
    }

    /** Canonical Java type name consistent across runtime Class objects and DEX-derived rule tokens. */
    public static String canonicalTypeName(Class<?> type) {
        if (type == null) return "";
        if (type.isArray()) {
            StringBuilder sb = new StringBuilder();
            Class<?> t = type;
            int dims = 0;
            while (t.isArray()) { dims++; t = t.getComponentType(); }
            sb.append(t.getName());
            for (int i = 0; i < dims; i++) sb.append("[]");
            return sb.toString();
        }
        if (type.isPrimitive()) return type.getName();
        return type.getName();
    }

    private static final String[] PRIMITIVES = {
            "int", "boolean", "long", "float", "double", "byte", "short", "char"
    };

    private static boolean isPrimitiveName(String s) {
        for (String p : PRIMITIVES) if (p.equals(s)) return true;
        return false;
    }

    // ---------- Pure decision helpers (unit-testable on host JVM) ----------

    public static boolean classShapeMatches(boolean exists, boolean actualIsInterface, boolean ruleIsInterface) {
        return exists && actualIsInterface == ruleIsInterface;
    }

    public static boolean typeTokenMatches(String token, String actualCanonicalType, Map<String, String> values) {
        if (token == null || actualCanonicalType == null) return false;
        if ("*".equals(token)) return true;
        if ("ref".equals(token)) return !isPrimitiveName(actualCanonicalType) && !"void".equals(actualCanonicalType);
        if (token.startsWith("@")) {
            String bound = values != null ? values.get(token.substring(1)) : null;
            return bound != null && !bound.isEmpty() && bound.equals(actualCanonicalType);
        }
        return token.equals(actualCanonicalType);
    }

    public static boolean fieldShapeMatches(Rule rule, String actualFieldCanonicalType, boolean actualStatic) {
        if (rule == null || !KIND_FIELD.equals(rule.kind)) return false;
        if (rule.isStatic != actualStatic) return false;
        return typeTokenMatches(rule.ftype, actualFieldCanonicalType, null);
    }

    public static boolean methodShapeMatches(Rule rule, Map<String, String> values,
                                              String[] actualParamCanonicalTypes,
                                              String actualReturnCanonicalType,
                                              boolean actualStatic) {
        if (rule == null || !KIND_METHOD.equals(rule.kind)) return false;
        if (rule.isStatic != actualStatic) return false;
        if (actualParamCanonicalTypes == null || rule.params == null
                || actualParamCanonicalTypes.length != rule.params.length) return false;
        for (int i = 0; i < rule.params.length; i++) {
            if (!typeTokenMatches(rule.params[i], actualParamCanonicalTypes[i], values)) return false;
        }
        return typeTokenMatches(rule.ret, actualReturnCanonicalType, values);
    }

    public static boolean methodAccepts(Rule rule, Method m, Map<String, String> values) {
        if (m == null) return false;
        Class<?>[] ps = m.getParameterTypes();
        String[] names = new String[ps.length];
        for (int i = 0; i < ps.length; i++) names[i] = canonicalTypeName(ps[i]);
        return methodShapeMatches(rule, values, names, canonicalTypeName(m.getReturnType()),
                Modifier.isStatic(m.getModifiers()));
    }

    public static boolean fieldAccepts(Rule rule, Field f) {
        if (f == null) return false;
        return fieldShapeMatches(rule, canonicalTypeName(f.getType()), Modifier.isStatic(f.getModifiers()));
    }

    // ---------- Reflection execution ----------

    public static Class<?> loadClassNoInit(String name, ClassLoader loader) {
        try {
            if (loader != null) return Class.forName(name, false, loader);
            return Class.forName(name, false, ClassLoader.getSystemClassLoader());
        } catch (Throwable t) {
            return null;
        }
    }

    public static List<Class<?>> resolveOwners(String ownerExpr, Map<String, String> values, ClassLoader loader) {
        List<Class<?>> out = new ArrayList<>();
        if (ownerExpr == null) return out;
        String rest = ownerExpr;
        int supers = 0;
        while (rest.startsWith("^")) { supers++; rest = rest.substring(1); }
        Class<?> base = null;
        if (rest.startsWith("@")) {
            String v = values.get(rest.substring(1));
            if (v != null && !v.isEmpty()) base = loadClassNoInit(v, loader);
        } else {
            base = loadClassNoInit(rest, loader);
        }
        if (base == null) return out;
        for (int i = 0; i < supers; i++) {
            base = base.getSuperclass();
            if (base == null) return out;
        }
        out.add(base);
        return out;
    }

    private static List<Field> findFields(Class<?> owner, String name, boolean hier) {
        List<Field> out = new ArrayList<>();
        Class<?> cur = owner;
        while (cur != null && cur != Object.class) {
            try {
                for (Field f : cur.getDeclaredFields()) {
                    if (f.getName().equals(name)) out.add(f);
                }
            } catch (Throwable ignored) {
            }
            if (!out.isEmpty() || !hier) break;
            cur = cur.getSuperclass();
        }
        return out;
    }

    private static List<Method> findMethods(Class<?> owner, String name, boolean hier) {
        List<Method> out = new ArrayList<>();
        Class<?> cur = owner;
        while (cur != null && cur != Object.class) {
            try {
                for (Method m : cur.getDeclaredMethods()) {
                    if (m.getName().equals(name)) out.add(m);
                }
            } catch (Throwable ignored) {
            }
            if (!out.isEmpty() || !hier) break;
            cur = cur.getSuperclass();
        }
        return out;
    }

    /** Evaluate one key against its registered rules. */
    public static String checkKey(String key, String value, Map<String, String> values, ClassLoader loader) {
        return checkKeyWithRules(key, value, values, loader, rulesForKey(key));
    }

    public static String checkKeyWithRules(String key, String value, Map<String, String> values,
                                           ClassLoader loader, List<Rule> rules) {
        if (value == null || value.isEmpty()) return R_NULL;
        if (rules == null || rules.isEmpty()) return R_NO_RULE;
        boolean sawOwner = false;
        boolean sawClass = false;
        for (Rule r : rules) {
            try {
                if (KIND_CLASS.equals(r.kind)) {
                    sawClass = true;
                    Class<?> c = loadClassNoInit(value, loader);
                    if (c != null && classShapeMatches(true, c.isInterface(), r.iface)) return R_OK;
                    continue;
                }
                List<Class<?>> owners = resolveOwners(r.owner, values, loader);
                if (owners.isEmpty()) continue;
                sawOwner = true;
                for (Class<?> owner : owners) {
                    if (KIND_FIELD.equals(r.kind)) {
                        for (Field f : findFields(owner, value, r.hier)) {
                            if (fieldAccepts(r, f)) return R_OK;
                        }
                    } else if (KIND_METHOD.equals(r.kind)) {
                        for (Method m : findMethods(owner, value, r.hier)) {
                            if (methodAccepts(r, m, values)) return R_OK;
                        }
                    }
                }
            } catch (Throwable ignored) {
                // Try remaining alternatives.
            }
        }
        if (!sawClass && !sawOwner) return R_OWNER_UNAVAILABLE;
        if (KIND_CLASS.equals(rules.get(0).kind)) return R_CLASS_MISSING;
        return R_MISMATCH;
    }

    /** Validate all declared String symbol fields of a table against built-in shape rules. */
    public static CheckResult checkTable(LauncherSymbols symbols, ClassLoader loader) {
        Map<String, String> values = valuesMap(symbols);
        CheckResult res = new CheckResult();
        for (String key : ALL_DECLARED_STRING_KEYS) {
            res.record(key, checkKey(key, values.get(key), values, loader));
        }
        return res;
    }
}
