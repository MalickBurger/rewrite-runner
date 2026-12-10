package io.github.skhokhlov.rewriterunner.lst.utils;

import java.util.List;

/**
 * Build units plus whether discovery found more candidates than the caller will process.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public record BuildUnitDiscoveryResult(List<BuildUnit> units, boolean truncated) {}
