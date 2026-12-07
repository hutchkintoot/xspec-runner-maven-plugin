package io.github.hutchkintoot.xspec.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class XSpecTestMojoTest {

    private static final int CORES = Runtime.getRuntime().availableProcessors();

    @Test
    void threads() {
        assertEquals(4, XSpecTestMojo.parseThreads("4"));
        assertEquals(1, XSpecTestMojo.parseThreads("0"));
        assertEquals(CORES, XSpecTestMojo.parseThreads("1C"));
        assertEquals(2 * CORES, XSpecTestMojo.parseThreads("2c"));
        assertEquals(Math.max(1, CORES / 2), XSpecTestMojo.parseThreads("0.5C"));
        assertThrows(IllegalArgumentException.class, () -> XSpecTestMojo.parseThreads("many"));
        for (String bad : new String[] {"NaNC", "InfinityC", "-InfinityC", "-1C", "0C"}) {
            assertThrows(IllegalArgumentException.class, () -> XSpecTestMojo.parseThreads(bad), bad);
        }
        assertEquals(Integer.MAX_VALUE, XSpecTestMojo.parseThreads("1e300C"));
    }

    @Test
    void topFramesShowsTheRootCause() {
        Exception e = new RuntimeException("outer", new ArrayStoreException("mismatch"));
        String text = XSpecTestMojo.topFrames(e, 2);
        assertTrue(text.startsWith("java.lang.ArrayStoreException: mismatch\n    at "), text);
        assertEquals(2, text.split("\n    at ").length - 1, text);
        assertTrue(text.endsWith(" more"), text);
    }
}
