package org.nevermute.android;

import java.util.*;

/** Pure policy calculations, independent of Android and file deletion. */
public final class CacheRules {
    private CacheRules() {}
    public static boolean keep(String mode, int rank, int latestCount, long cachedAt, int days, long now) {
        switch (mode) {
            case "none": return false;
            case "latest": return rank < Math.max(0, latestCount);
            case "days": return cachedAt > 0 && now - cachedAt <= Math.max(0L, days) * 86400000L;
            case "all": return true;
            default: return true;
        }
    }
    public static long remaining(long limit, long used) {
        return limit <= 0 || used >= limit ? 0 : limit - Math.max(0, used);
    }
    public static long sum(long a, long b) {
        if (a < 0 || b < 0 || a > Long.MAX_VALUE - b) return Long.MAX_VALUE;
        return a + b;
    }
}
