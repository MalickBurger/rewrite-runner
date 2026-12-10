package io.github.skhokhlov.rewriterunner.plugin;

import io.github.skhokhlov.rewriterunner.ExecutorOutcome;
import io.github.skhokhlov.rewriterunner.ExecutorPhase;
import io.github.skhokhlov.rewriterunner.LogicalExecutor;
import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Runs an official OpenRewrite build plugin through the target project's build tool.
 *
 * <p>The build-tool-specific strategies only construct commands and patch locations; this class
 * owns the shared execution contract:
 *
 * <ol>
 *   <li>run dry-run to generate a patch,
 *   <li>parse generated patch files for formatted output,
 *   <li>run apply when changes exist and the caller is not in dry-run mode.
 * </ol>
 *
 * <p>{@code projectDir} is the repository root used to rebase patch paths. Diffs and result keys
 * are reported relative to this directory.
 *
 * <p>{@code runDir} is the working directory the build command actually runs in. Equals {@code
 * projectDir} for a root-level invocation; for an orphan (root-less monorepo) build unit it is the
 * subdirectory of the unit, so patches produced there are rebased to {@code projectDir}.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class DirectPluginExecutor {
    /**
     * The {@code execute} function: runs {@code command} in {@code dir}, capturing output into
     * {@code output} when non-null, and returns the exit code or {@code null}.
     *
     * <p>NOTE(java-port): was the Kotlin function type {@code (Path, List<String>, StringBuilder?)
     * -> Int?}.
     */
    @FunctionalInterface
    public interface CommandExecutor {
        @Nullable Integer execute(Path dir, List<String> command, @Nullable StringBuilder output);
    }

    private static final Pattern LINE_SEPARATOR = Pattern.compile("\r\n|\n|\r");

    private final Path projectDir;
    private final boolean dryRun;
    private final CommandExecutor execute;
    private final Path runDir;
    private final LogicalExecutor executor;
    private final Consumer<PluginProcessAttempt> attemptCollector;

    public DirectPluginExecutor(
            Path projectDir, boolean dryRun, CommandExecutor execute, LogicalExecutor executor) {
        this(projectDir, dryRun, execute, projectDir, executor, attempt -> {});
    }

    public DirectPluginExecutor(
            Path projectDir,
            boolean dryRun,
            CommandExecutor execute,
            LogicalExecutor executor,
            Consumer<PluginProcessAttempt> attemptCollector) {
        this(projectDir, dryRun, execute, projectDir, executor, attemptCollector);
    }

    public DirectPluginExecutor(
            Path projectDir,
            boolean dryRun,
            CommandExecutor execute,
            Path runDir,
            LogicalExecutor executor,
            Consumer<PluginProcessAttempt> attemptCollector) {
        this.projectDir = projectDir;
        this.dryRun = dryRun;
        this.execute = execute;
        this.runDir = runDir;
        this.executor = executor;
        this.attemptCollector = attemptCollector;
    }

    public PluginRunResult run(DirectPluginInvocation invocation) {
        StringBuilder pluginOutput = new StringBuilder();
        long dryRunStartedAt = System.nanoTime();
        Integer dryRunExit = execute.execute(runDir, invocation.dryRunCommand(), pluginOutput);
        long dryRunDurationMillis = elapsedMillis(dryRunStartedAt);
        if (dryRunExit == null || dryRunExit != 0) {
            String message = invocation.dryRunFailureMessage().apply(dryRunExit);
            record(
                    ExecutorPhase.PLUGIN_DRY_RUN,
                    dryRunDurationMillis,
                    failureOutcome(dryRunExit, message),
                    dryRunExit,
                    message);
            return new PluginRunResult.Failed(message);
        }

        // Exit 0 is not evidence that the plugin ran the whole recipe: a declarative recipe whose
        // recipeList names a missing recipe logs the gap at ERROR, runs the entries it could
        // resolve, and still exits 0 with real patches. Verify the stage's own success from the
        // captured output instead of trusting the exit code, and do it before the diff check so a
        // gap is caught whether or not patches were produced. Failing here (rather than after
        // apply) also keeps a partial migration off disk; the caller falls through to the LST
        // stage, whose recipe classpath is resolved independently and may hold what was missing.
        String unresolvedMessage =
                invocation.unresolvedRecipeFailure().apply(pluginOutput.toString());
        if (unresolvedMessage != null) {
            record(
                    ExecutorPhase.PLUGIN_DRY_RUN,
                    dryRunDurationMillis,
                    ExecutorOutcome.FAILED,
                    dryRunExit,
                    unresolvedMessage);
            return new PluginRunResult.Failed(unresolvedMessage);
        }

        Map<Path, String> diffs = parseDiffs(invocation.patchFiles().get());
        if (diffs.isEmpty()) {
            record(
                    ExecutorPhase.PLUGIN_DRY_RUN,
                    dryRunDurationMillis,
                    ExecutorOutcome.NO_CHANGES,
                    dryRunExit);
            return PluginRunResult.NoChanges.INSTANCE;
        }
        record(
                ExecutorPhase.PLUGIN_DRY_RUN,
                dryRunDurationMillis,
                ExecutorOutcome.SUCCESS,
                dryRunExit);

        if (!dryRun) {
            long applyStartedAt = System.nanoTime();
            Integer applyExit = execute.execute(runDir, invocation.applyCommand(), pluginOutput);
            long applyDurationMillis = elapsedMillis(applyStartedAt);
            if (applyExit == null || applyExit != 0) {
                String message = invocation.applyFailureMessage().apply(applyExit);
                record(
                        ExecutorPhase.PLUGIN_APPLY,
                        applyDurationMillis,
                        failureOutcome(applyExit, message),
                        applyExit,
                        message);
                return new PluginRunResult.Failed(message);
            }
            record(
                    ExecutorPhase.PLUGIN_APPLY,
                    applyDurationMillis,
                    ExecutorOutcome.SUCCESS,
                    applyExit);
        }

        List<Path> changedFiles;
        if (dryRun) {
            changedFiles = List.of();
        } else {
            changedFiles = new ArrayList<>(diffs.size());
            for (Path path : diffs.keySet()) {
                changedFiles.add(projectDir.resolve(path));
            }
        }
        return new PluginRunResult.Success(
                changedFiles,
                diffs,
                invocation.estimatedTimeSaved().apply(pluginOutput.toString()));
    }

    private void record(
            ExecutorPhase phase,
            long durationMillis,
            ExecutorOutcome outcome,
            @Nullable Integer exitCode) {
        record(phase, durationMillis, outcome, exitCode, null);
    }

    private void record(
            ExecutorPhase phase,
            long durationMillis,
            ExecutorOutcome outcome,
            @Nullable Integer exitCode,
            @Nullable String message) {
        attemptCollector.accept(
                new PluginProcessAttempt(
                        executor,
                        phase,
                        relativeWorkingDirectory(),
                        durationMillis,
                        outcome,
                        exitCode,
                        message));
    }

    private String relativeWorkingDirectory() {
        Path root = projectDir.toAbsolutePath().normalize();
        Path workingDirectory = runDir.toAbsolutePath().normalize();
        if (!workingDirectory.startsWith(root)) {
            return ".";
        }
        String relative = root.relativize(workingDirectory).toString().replace('\\', '/');
        return relative.isEmpty() ? "." : relative;
    }

    private static ExecutorOutcome failureOutcome(@Nullable Integer exitCode, String message) {
        if (containsIgnoreCase(message, "OutOfMemoryError")) {
            return ExecutorOutcome.CONFIRMED_HEAP_OOM;
        }
        if ((exitCode != null && exitCode == 137) || message.contains("137")) {
            return ExecutorOutcome.LIKELY_OOM;
        }
        return ExecutorOutcome.FAILED;
    }

    // NOTE(java-port): Kotlin's contains(other, ignoreCase = true) is a regionMatches scan.
    private static boolean containsIgnoreCase(String text, String other) {
        for (int index = 0; index <= text.length() - other.length(); index++) {
            if (text.regionMatches(true, index, other, 0, other.length())) {
                return true;
            }
        }
        return false;
    }

    private static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    private Map<Path, String> parseDiffs(List<DirectPluginPatchFile> patchFiles) {
        List<DirectPluginPatchFile> existing = new ArrayList<>();
        for (DirectPluginPatchFile patchFile : patchFiles) {
            if (Files.exists(patchFile.file())) {
                existing.add(patchFile);
            }
        }
        Map<Path, String> diffs = new LinkedHashMap<>();
        for (DirectPluginPatchFile patchFile : existing) {
            Path baseRelative = relativeToProject(patchFile.baseDir());
            String content;
            try {
                content = new String(Files.readAllBytes(patchFile.file()), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
            for (Map.Entry<Path, String> entry : PatchParser.parse(content).entrySet()) {
                Path rebasedPath = relativeToProject(patchFile.baseDir().resolve(entry.getKey()));
                diffs.put(rebasedPath, rebaseDiff(entry.getValue(), baseRelative));
            }
        }
        return diffs;
    }

    private Path relativeToProject(Path path) {
        Path normalizedProject = projectDir.toAbsolutePath().normalize();
        Path normalizedPath = path.toAbsolutePath().normalize();
        return normalizedProject.relativize(normalizedPath);
    }

    private static String rebaseDiff(String diff, Path baseRelative) {
        if (baseRelative.toString().isEmpty()) {
            return diff;
        }

        String prefix = baseRelative.toString().replace('\\', '/');
        List<String> lines = new ArrayList<>();
        for (String line : LINE_SEPARATOR.split(diff, -1)) {
            if (line.startsWith("diff --git ")) {
                lines.add(rebaseGitHeader(line, prefix));
            } else if (line.startsWith("--- ")) {
                lines.add(rebasePatchHeader(line, prefix));
            } else if (line.startsWith("+++ ")) {
                lines.add(rebasePatchHeader(line, prefix));
            } else {
                lines.add(line);
            }
        }
        return String.join("\n", lines) + (diff.endsWith("\n") ? "\n" : "");
    }

    private static String rebaseGitHeader(String line, String prefix) {
        String[] parts = line.split(Pattern.quote(" "), -1);
        if (parts.length != 4) {
            return line;
        }
        return String.join(
                " ",
                List.of(
                        parts[0],
                        parts[1],
                        prefixDiffPath(parts[2], prefix),
                        prefixDiffPath(parts[3], prefix)));
    }

    private static String rebasePatchHeader(String line, String prefix) {
        String marker = line.substring(0, Math.min(4, line.length()));
        String rest = line.substring(Math.min(4, line.length()));
        int tab = rest.indexOf('\t');
        String path = tab < 0 ? rest : rest.substring(0, tab);
        String suffix = rest.startsWith(path) ? rest.substring(path.length()) : rest;
        return marker + prefixDiffPath(path, prefix) + suffix;
    }

    private static String prefixDiffPath(String receiver, String prefix) {
        if (receiver.equals("/dev/null")) {
            return receiver;
        } else if (receiver.startsWith("a/")) {
            return "a/" + prefix + "/" + receiver.substring("a/".length());
        } else if (receiver.startsWith("b/")) {
            return "b/" + prefix + "/" + receiver.substring("b/".length());
        } else {
            return prefix + "/" + receiver;
        }
    }
}
