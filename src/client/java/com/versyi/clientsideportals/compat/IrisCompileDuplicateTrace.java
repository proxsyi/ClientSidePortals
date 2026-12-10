package com.versyi.clientsideportals.compat;

import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Diagnostic only. No shader handles, no rendering edits, and no source text in logs. */
public final class IrisCompileDuplicateTrace {
    private static final int MAX_KEYS = 2048;
    private static final int MAX_SOURCE_CHARS = 8 * 1024 * 1024;
    private static final ThreadLocal<Scope> CURRENT = new ThreadLocal<>();
    private static long overworldReports, netherReports;
    private record Key(String stage, String fullSource) {}
    private static final class Scope {
        final String route;
        final Set<Key> seen = new HashSet<>();
        int sourceChars, calls, duplicates, notClassified;
        boolean pendingDuplicate;
        long started, totalNs, duplicateNs;
        Scope(String route) { this.route = route; }
    }

    private IrisCompileDuplicateTrace() {}

    public static boolean enabled() {
        return Boolean.getBoolean("clientSidePortals.traceIrisCompileDuplicates");
    }

    public static void clear() { CURRENT.remove(); }

    public static void beginScope(Object dimension) {
        clear();
        if (enabled()) CURRENT.set(new Scope(String.valueOf(dimension)));
    }

    public static void beginCompile(Object type, String source) {
        Scope scope = CURRENT.get();
        if (scope == null) return;
        scope.pendingDuplicate = false;
        var key = new Key(((Enum<?>) type).name(), source);
        if (scope.seen.contains(key)) scope.pendingDuplicate = true;
        else if (scope.seen.size() >= MAX_KEYS || source.length() > MAX_SOURCE_CHARS - scope.sourceChars)
            scope.notClassified++;
        else {
            scope.seen.add(key);
            scope.sourceChars += source.length();
        }
        // Exclude Java equality/hash and diagnostic allocation from driver timing.
        scope.started = System.nanoTime();
    }

    public static void endCompile() {
        Scope scope = CURRENT.get();
        if (scope == null || scope.started == 0) return;
        long ns = System.nanoTime() - scope.started;
        scope.started = 0;
        scope.calls++;
        scope.totalNs += ns;
        if (scope.pendingDuplicate) {
            scope.duplicates++;
            scope.duplicateNs += ns;
        }
    }

    public static void endScope() {
        Scope scope = CURRENT.get();
        clear();
        if (scope == null || scope.calls == 0) return;
        int unique = scope.seen.size();
        scope.seen.clear(); // No source text outlives measurement.
        LoggerFactory.getLogger("client_side_portals").info(String.format(Locale.ROOT,
                "Iris compile duplicates destination=%s calls=%d unique=%d duplicate=%d unclassified=%d "
                        + "glCompileShader_total_ms=%.3f duplicate_call_ms=%.3f",
                scope.route, scope.calls, unique, scope.duplicates, scope.notClassified,
                scope.totalNs / 1_000_000.0, scope.duplicateNs / 1_000_000.0));
        if (scope.notClassified != 0 || scope.calls != unique + scope.duplicates) return;
        if (scope.route.equals("minecraft:overworld")) overworldReports++;
        if (scope.route.equals("minecraft:the_nether")) netherReports++;
    }

    public static long overworldReports() { return overworldReports; }
    public static long netherReports() { return netherReports; }
}
