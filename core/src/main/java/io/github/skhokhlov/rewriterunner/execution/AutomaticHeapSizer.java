package io.github.skhokhlov.rewriterunner.execution;

import org.jspecify.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.util.List;

/**
 * Container-aware automatic heap sizing. The JDK reports the active cgroup limit through
 * com.sun.management.OperatingSystemMXBean on supported runtimes, so no host-memory fallback is
 * used when detection is unavailable.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class AutomaticHeapSizer {
    private static final long MIB = 1024L * 1024L;
    private static final long GIB = 1024L * MIB;
    private static final long RESERVE = 512L * MIB;
    private static final long CAP = 16L * GIB;

    private AutomaticHeapSizer() {}

    public static @Nullable Long detectedTotalMemory() {
        OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
        if (!(bean instanceof com.sun.management.OperatingSystemMXBean os)) {
            return null;
        }
        long total = os.getTotalMemorySize();
        return total > 0 ? total : null;
    }

    public static EffectiveJvmArguments automaticArgs(@Nullable Long totalMemoryBytes) {
        if (totalMemoryBytes == null || totalMemoryBytes <= 0) {
            return new EffectiveJvmArguments(
                    List.of(),
                    JvmConfigurationSource.TOOL_DEFAULT,
                    null,
                    "Could not detect container memory; retaining the JVM/build-tool default heap");
        }
        long total = totalMemoryBytes;
        double raw;
        if (total < GIB) {
            raw = total * 0.50;
        } else {
            raw = Math.min(Math.min(total * 0.70, (double) (total - RESERVE)), (double) CAP);
        }
        // NOTE(java-port): Kotlin's Double.toLong() truncates (and saturates) exactly like a cast.
        long bytes = Math.max((long) Math.floor(raw / MIB), 1L) * MIB;
        @Nullable String warning;
        if (total < GIB) {
            warning =
                    "Low available memory ("
                            + formatBytes(total)
                            + "); automatic heap is conservative";
        } else {
            warning = null;
        }
        return new EffectiveJvmArguments(
                List.of("-Xmx" + (bytes / MIB) + "m"),
                JvmConfigurationSource.AUTOMATIC,
                bytes,
                warning);
    }

    /** Internal API: not part of the supported library surface. */
    public static String formatBytes(long bytes) {
        if (bytes % GIB == 0L) {
            return (bytes / GIB) + " GiB";
        }
        return (bytes / MIB) + " MiB";
    }
}
