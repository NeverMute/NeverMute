package org.nevermute.android;

import org.junit.Test;
import static org.junit.Assert.*;

public class CacheRulesTest {
    @Test public void latestRetainsOnlyTheRequestedKnownPosts() {
        assertTrue(CacheRules.keep("latest", 23,24,0,30,0));
        assertFalse(CacheRules.keep("latest",24,24,0,30,0));
        assertFalse(CacheRules.keep("none",0,24,0,30,0));
        assertTrue(CacheRules.keep("all",100000,24,0,30,0));
    }
    @Test public void retentionUsesLocalCacheTimeAndBoundary() {
        long now=40L*86400000L;
        assertTrue(CacheRules.keep("days",0,24,10L*86400000L,30,now));
        assertFalse(CacheRules.keep("days",0,24,9L*86400000L,30,now));
        assertFalse(CacheRules.keep("days",0,24,0,30,now));
    }
    @Test public void budgetsDoNotOverflowOrGoNegative() {
        assertEquals(0,CacheRules.remaining(10,11));
        assertEquals(7,CacheRules.remaining(10,3));
        assertEquals(Long.MAX_VALUE,CacheRules.sum(Long.MAX_VALUE-2,3));
    }
}
