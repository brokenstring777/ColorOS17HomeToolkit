package io.github.c17hometoolkit;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Pure-JDK codec and validation for the L1 symbol cache.
 *
 * <p>Cache entries are plain data (symbol key -> symbol name). They are keyed by launcher versionCode,
 * PROBE_SCHEMA_VERSION and launcher APK SHA-256, and never contain class bytecode or arbitrary commands.
 * Corrupt or schema-mismatched files are rejected as a whole; individual malformed entry lines are
 * skipped without discarding valid sibling entries.
 */
public final class SymbolCachePolicy {
    public static final int SCHEMA_VERSION = 1;
    private static final String MAGIC = "C17SYM1";

    private static final Pattern KEY_RE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,79}");
    private static final Pattern VAL_RE = Pattern.compile("[A-Za-z_$][A-Za-z0-9_.$]{0,199}");

    public static final class DecodeResult {
        public final boolean valid;
        public final String error;
        public final long versionCode;
        public final String apkSha256;
        public final int schemaVersion;
        public final Map<String, String> entries;
        public final int skippedLines;

        DecodeResult(boolean valid, String error, long versionCode, String apkSha256,
                     int schemaVersion, Map<String, String> entries, int skippedLines) {
            this.valid = valid;
            this.error = error;
            this.versionCode = versionCode;
            this.apkSha256 = apkSha256;
            this.schemaVersion = schemaVersion;
            this.entries = Collections.unmodifiableMap(entries);
            this.skippedLines = skippedLines;
        }
    }

    private SymbolCachePolicy() {}

    public static boolean isSafeSymbolValue(String v) {
        return v != null && VAL_RE.matcher(v).matches();
    }

    public static boolean isValidKey(String k) {
        return k != null && KEY_RE.matcher(k).matches();
    }

    public static String encode(long versionCode, String apkSha256, Map<String, String> entries) {
        if (versionCode <= 0L) throw new IllegalArgumentException("invalid versionCode");
        if (apkSha256 == null || !apkSha256.matches("[0-9a-f]{16,64}")) {
            throw new IllegalArgumentException("invalid apkSha256");
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> e : entries.entrySet()) {
            if (!isValidKey(e.getKey()) || !isSafeSymbolValue(e.getValue())) {
                throw new IllegalArgumentException("unsafe cache entry: " + e.getKey());
            }
            sorted.put(e.getKey(), e.getValue());
        }
        StringBuilder sb = new StringBuilder();
        sb.append(MAGIC).append('\n');
        sb.append("versionCode=").append(versionCode).append('\n');
        sb.append("schema=").append(SCHEMA_VERSION).append('\n');
        sb.append("apkSha256=").append(apkSha256).append('\n');
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            sb.append("entry.").append(e.getKey()).append('=').append(e.getValue()).append('\n');
        }
        return sb.toString();
    }

    public static DecodeResult decode(String text) {
        if (text == null || text.isEmpty()) {
            return invalid("EMPTY");
        }
        String[] lines = text.split("\n", -1);
        if (lines.length < 4 || !MAGIC.equals(lines[0].trim())) {
            return invalid("BAD_MAGIC");
        }
        long versionCode = -1L;
        String sha = null;
        int schema = -1;
        TreeMap<String, String> entries = new TreeMap<>();
        int skipped = 0;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            if (line.isEmpty()) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) { skipped++; continue; }
            String k = line.substring(0, eq);
            String v = line.substring(eq + 1);
            if ("versionCode".equals(k)) {
                try { versionCode = Long.parseLong(v); } catch (NumberFormatException nfe) { skipped++; }
            } else if ("schema".equals(k)) {
                try { schema = Integer.parseInt(v); } catch (NumberFormatException nfe) { skipped++; }
            } else if ("apkSha256".equals(k)) {
                sha = v;
            } else if (k.startsWith("entry.")) {
                String key = k.substring(6);
                if (isValidKey(key) && isSafeSymbolValue(v)) {
                    entries.put(key, v);
                } else {
                    skipped++;
                }
            }
        }
        if (versionCode <= 0L) return invalid("MISSING_VERSION_CODE");
        if (schema != SCHEMA_VERSION) {
            return new DecodeResult(false, "SCHEMA_MISMATCH", versionCode, sha, schema, entries, skipped);
        }
        if (sha == null || !sha.matches("[0-9a-f]{16,64}")) return invalid("BAD_SHA256");
        return new DecodeResult(true, null, versionCode, sha, schema, entries, skipped);
    }

    private static DecodeResult invalid(String reason) {
        return new DecodeResult(false, reason, 0L, null, -1, new TreeMap<String, String>(), 0);
    }

    public static boolean isUsableFor(DecodeResult d, long expectedVersionCode, String expectedSha256) {
        if (d == null || !d.valid) return false;
        if (d.versionCode != expectedVersionCode || d.schemaVersion != SCHEMA_VERSION) return false;
        return expectedSha256 != null && expectedSha256.equals(d.apkSha256);
    }
}
