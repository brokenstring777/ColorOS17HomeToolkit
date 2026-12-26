package io.github.c17hometoolkit;

import java.util.HashMap;
import java.util.Map;

public class SymbolCachePolicyTest {
    private static void check(boolean c, String m) { if (!c) throw new AssertionError(m); }

    public static void main(String[] args) {
        Map<String, String> in = new HashMap<>();
        in.put("swipeHandlerClass", "com.oplus.quickstep.gesture.c");
        in.put("innerClassKey", "com.foo.Bar$Inner");
        in.put("shortObfKey", "L2");
        String sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        String text = SymbolCachePolicy.encode(170060004L, sha, in);
        SymbolCachePolicy.DecodeResult d = SymbolCachePolicy.decode(text);
        check(d.valid && d.entries.size() == 3, "round-trip entries");
        check("com.foo.Bar$Inner".equals(d.entries.get("innerClassKey")), "round-trip inner class value");
        check(d.skippedLines == 0, "no skipped lines on clean encode");
        check(SymbolCachePolicy.isUsableFor(d, 170060004L, sha), "cache usable for matching fp");
        check(!SymbolCachePolicy.isUsableFor(d, 170060005L, sha), "different versionCode rejected");
        check(!SymbolCachePolicy.isUsableFor(d, 170060004L, "aaaaaaaaaaaaaaaa"), "different APK sha rejected");

        // Bad magic / schema mismatch
        check(!SymbolCachePolicy.decode("garbage\nversionCode=1\nschema=1\napkSha256=" + sha + "\n").valid,
                "bad magic rejected");
        SymbolCachePolicy.DecodeResult schemaBad = SymbolCachePolicy.decode(
                text.replace("schema=1", "schema=999"));
        check(!schemaBad.valid && "SCHEMA_MISMATCH".equals(schemaBad.error), "schema mismatch rejected");

        // Malformed individual lines skipped without killing valid entries
        String dirty = text + "entry.bad value=has space\nentry.alsoBad=has=equals\nentry.cleanK=okName\nbrokenline\n";
        SymbolCachePolicy.DecodeResult dd = SymbolCachePolicy.decode(dirty);
        check(dd.valid, "dirty file still valid overall");
        check("okName".equals(dd.entries.get("cleanK")), "clean sibling entry decoded");
        check(!dd.entries.containsKey("bad value") && !dd.entries.containsKey("alsoBad"), "unsafe lines excluded");
        check(dd.skippedLines == 3, "expected 3 skipped lines, got " + dd.skippedLines);

        // Encode rejects injection values (newlines / '=')
        Map<String, String> evil = new HashMap<>();
        evil.put("okKey", "foo\nschema=999");
        boolean threw = false;
        try { SymbolCachePolicy.encode(170060004L, sha, evil); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "encode must reject newline injection");

        System.out.println("SymbolCachePolicyTest passed");
    }
}
