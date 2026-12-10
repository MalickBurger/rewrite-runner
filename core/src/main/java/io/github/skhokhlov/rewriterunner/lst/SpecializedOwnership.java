package io.github.skhokhlov.rewriterunner.lst;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

public final class SpecializedOwnership {
    private SpecializedOwnership() {}

    public static final Set<String> EXTENSIONS =
            Collections.unmodifiableSet(
                    new LinkedHashSet<>(
                            List.of(
                                    ".hcl",
                                    ".tf",
                                    ".tfvars",
                                    ".proto",
                                    ".dockerfile",
                                    ".containerfile")));

    public static final List<String> STAGE0_EXCLUDE_GLOBS =
            List.of(
                    "**/*.hcl",
                    "**/*.tf",
                    "**/*.tfvars",
                    "**/*.proto",
                    "**/*.dockerfile",
                    "**/*.containerfile",
                    "**/Dockerfile*",
                    "**/Containerfile*");
}
