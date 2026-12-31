package io.github.c17hometoolkit;

/**
 * Pure-Java context resolution policy for early Application.attach() hooks.
 *
 * <p>During Application.attach(Context) after-hook, LoadedApk.mApplication has not been assigned
 * yet, so {@code app.getApplicationContext()} returns null even though the Application instance
 * itself is non-null and already has its base context attached. Resolution order:
 * non-null {@code app.getApplicationContext()} -> non-null {@code app} itself -> non-null previous
 * context. Zero Android dependencies so host JVM unit tests exercise every branch directly.
 */
final class ContextResolvePolicy {
    interface AppContextProvider<T> {
        T applicationContextOf(T app);
    }

    private ContextResolvePolicy() {}

    static <T> T resolveOrSelf(T app, T previousContext, AppContextProvider<T> provider) {
        if (app != null && provider != null) {
            try {
                T ac = provider.applicationContextOf(app);
                if (ac != null) return ac;
            } catch (Throwable ignored) {
                // Provider not ready or threw: fall back to the Application object itself.
            }
        }
        if (app != null) return app;
        return previousContext;
    }
}
