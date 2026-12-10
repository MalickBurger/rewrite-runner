package io.github.skhokhlov.rewriterunner.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

class JvmArgumentPolicyTest {

    @Test
    @DisplayName("automatic heap sizing follows low-memory, reserve, and cap boundaries")
    void automaticHeapSizingFollowsLowMemoryReserveAndCapBoundaries() {
        long mib = 1024L * 1024L;
        long gib = 1024L * mib;

        assertEquals("-Xmx256m", single(AutomaticHeapSizer.automaticArgs(512 * mib).args()));
        assertEquals("-Xmx512m", single(AutomaticHeapSizer.automaticArgs(gib).args()));
        assertEquals("-Xmx1433m", single(AutomaticHeapSizer.automaticArgs(2 * gib).args()));
        assertEquals("-Xmx5734m", single(AutomaticHeapSizer.automaticArgs(8 * gib).args()));
        assertEquals("-Xmx16384m", single(AutomaticHeapSizer.automaticArgs(32 * gib).args()));
    }

    @Test
    @DisplayName("runner arguments are exact and suppress automatic heap sizing")
    void runnerArgumentsAreExactAndSuppressAutomaticHeapSizing() {
        EffectiveJvmArguments resolved =
                JvmArgumentPolicy.forWorker(
                        List.of("-XX:+HeapDumpOnOutOfMemoryError"),
                        List.of("-Xmx3g"),
                        8L * 1024L * 1024L * 1024L);

        assertEquals(List.of("-XX:+HeapDumpOnOutOfMemoryError", "-Xmx3g"), resolved.args());
        assertEquals(JvmConfigurationSource.RUNNER, resolved.source());
        assertEquals(3L * 1024L * 1024L * 1024L, resolved.maximumHeapBytes());
    }

    @Test
    @DisplayName("inherited JDK options preserve external policy and suppress automatic args")
    void inheritedJdkOptionsPreserveExternalPolicyAndSuppressAutomaticArgs() {
        EffectiveJvmArguments resolved =
                JvmArgumentPolicy.forWorker(
                        List.of(),
                        List.of(),
                        Map.of("JAVA_TOOL_OPTIONS", "-Xmx2g"),
                        8L * 1024L * 1024L * 1024L);

        assertTrue(resolved.args().isEmpty());
        assertEquals(JvmConfigurationSource.ENVIRONMENT, resolved.source());
    }

    private static <T> T single(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (list.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return list.get(0);
    }
}
