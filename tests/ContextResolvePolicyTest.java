package io.github.c17hometoolkit;

public final class ContextResolvePolicyTest {
    private static final class FakeApp {
        final String name;
        final FakeApp appContext;
        final boolean throwOnGet;

        FakeApp(String name, FakeApp appContext, boolean throwOnGet) {
            this.name = name;
            this.appContext = appContext;
            this.throwOnGet = throwOnGet;
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    public static void main(String[] args) {
        ContextResolvePolicy.AppContextProvider<FakeApp> provider =
                new ContextResolvePolicy.AppContextProvider<FakeApp>() {
                    @Override
                    public FakeApp applicationContextOf(FakeApp a) {
                        if (a.throwOnGet) throw new IllegalStateException("attach not ready");
                        return a.appContext;
                    }
                };

        // 1. Normal case after LoadedApk.mApplication is assigned: getApplicationContext() non-null -> use it.
        FakeApp realAppContext = new FakeApp("ctx", null, false);
        FakeApp appAfterCreate = new FakeApp("app", realAppContext, false);
        check(ContextResolvePolicy.resolveOrSelf(appAfterCreate, null, provider) == realAppContext,
                "resolveContext prefers non-null app.getApplicationContext() when available");

        // 2. Application.attach() phase: getApplicationContext() returns null -> fall back to app itself (non-null).
        FakeApp appDuringAttach = new FakeApp("app_attach", null, false);
        check(ContextResolvePolicy.resolveOrSelf(appDuringAttach, null, provider) == appDuringAttach,
                "resolveContext falls back to non-null app itself during Application.attach");

        // 3. Provider throws during early attach -> still falls back to non-null app itself.
        FakeApp appThrowing = new FakeApp("app_throw", null, true);
        check(ContextResolvePolicy.resolveOrSelf(appThrowing, null, provider) == appThrowing,
                "resolveContext recovers from provider exception to app itself");

        // 4. app == null -> fall back to previously resolved non-null context; null provider also falls back to app.
        check(ContextResolvePolicy.resolveOrSelf(null, realAppContext, provider) == realAppContext,
                "resolveContext uses previous non-null context when app is null");
        check(ContextResolvePolicy.resolveOrSelf(null, null, provider) == null,
                "resolveContext returns null only when every candidate is null");
        check(ContextResolvePolicy.resolveOrSelf(appDuringAttach, realAppContext, null) == appDuringAttach,
                "resolveContext with null provider still returns non-null app before previous context");
        check(ContextResolvePolicy.resolveOrSelf(appDuringAttach, realAppContext, provider) == appDuringAttach,
                "resolveContext never lets stale previous context override non-null app");

        System.out.println("ContextResolvePolicyTest passed");
    }
}
