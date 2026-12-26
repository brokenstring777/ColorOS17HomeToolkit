package io.github.c17hometoolkit;

public final class InstallStatusPolicyTest {
    public static void main(String[] args) {
        check(InstallStatusPolicy.shouldAttempt(InstallStatusPolicy.NOT_STARTED, 0), "not started should attempt");
        check(InstallStatusPolicy.shouldAttempt(InstallStatusPolicy.ROLLED_BACK, 1), "rolled back should retry");
        check(InstallStatusPolicy.shouldAttempt(InstallStatusPolicy.DEFERRED, 2), "deferred should retry");
        check(InstallStatusPolicy.shouldAttempt(null, 0), "null status treated as never started");
        check(!InstallStatusPolicy.shouldAttempt(InstallStatusPolicy.FAILED, InstallStatusPolicy.MAX_GROUP_ATTEMPTS),
                "must stop retrying at MAX_GROUP_ATTEMPTS");
        check(!InstallStatusPolicy.shouldAttempt(InstallStatusPolicy.INSTALLED, 1), "installed is settled");
        check(!InstallStatusPolicy.shouldAttempt(InstallStatusPolicy.DEGRADED, 1), "degraded keeps hooks and is settled");
        check(!InstallStatusPolicy.shouldAttempt(InstallStatusPolicy.INACTIVE, 1), "inactive gate is settled");

        check(!InstallStatusPolicy.shouldTripFailure(InstallStatusPolicy.RUNTIME_ERROR_TRIP_THRESHOLD - 1),
                "errors below threshold must not permanently disable hook");
        check(InstallStatusPolicy.shouldTripFailure(InstallStatusPolicy.RUNTIME_ERROR_TRIP_THRESHOLD),
                "errors at threshold must trip circuit breaker");

        check("失败已回滚".equals(InstallStatusPolicy.statusLabelZh(InstallStatusPolicy.ROLLED_BACK)), "zh label");
        String dirty = "  line1\nline2\r\n  ";
        check("line1 line2".equals(InstallStatusPolicy.sanitizeDetail(dirty)), "sanitize strips newlines");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 300; i++) sb.append('x');
        check(InstallStatusPolicy.sanitizeDetail(sb.toString()).length() <= 243, "sanitize bounds detail length");

        java.util.List<String> mixed = java.util.Arrays.asList(
                InstallStatusPolicy.INSTALLED, InstallStatusPolicy.ROLLED_BACK, InstallStatusPolicy.DEGRADED);
        check(InstallStatusPolicy.ROLLED_BACK.equals(InstallStatusPolicy.worstStatus(mixed)), "worst status picks rollback");
        System.out.println("InstallStatusPolicyTest passed");
    }

    private static void check(boolean cond, String message) {
        if (!cond) throw new AssertionError(message);
    }
}