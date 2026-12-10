package io.github.skhokhlov.rewriterunner;

import io.github.skhokhlov.rewriterunner.apply.WriteOutcome;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;

/**
 * Diagnostic info about which execution path produced the run and how its classpath was assembled.
 *
 * @param stageUsed The stage that produced the run, or {@code null} when every LST stage produced
 *     an empty classpath (recipe ran semantically blind — see #68).
 * @param resolvedJarCount Number of {@code .jar} entries on the LST classpath (project class
 *     directories excluded). {@code 0} when {@code stageUsed} is {@link UsedExecutionStage#PLUGIN}
 *     (the plugin handled resolution internally) or {@code null}.
 * @param parseFailures Non-fatal failures collected across every parser the LST pipeline ran
 *     <i>and</i> the classpath-resolution stages. The signals end up here:
 *     <ul>
 *       <li><b>{@link org.openrewrite.tree.ParseError} SourceFiles</b> in the parser output — the
 *           parser produced a stub instead of a real LST node. The {@code ParseError} itself still
 *           appears in {@link io.github.skhokhlov.rewriterunner.lst.LstBuildResult#sourceFiles()},
 *           so callers can inspect it.
 *       <li><b>Silently dropped files</b> — the parser was given a file but returned nothing for
 *           it. The reason is {@code "silently dropped by <parser>"}.
 *       <li><b>Thrown exceptions</b> from {@code parser.parse(...)} — caught so the build does not
 *           abort. One entry is recorded for every file in the batch that threw.
 *       <li><b>Malformed Maven coordinate strings</b> encountered while resolving the LST classpath
 *           via Stage 2 / Stage 3. The {@code path} field holds the offending coordinate, the
 *           {@code reason} is {@code "illegal Maven coordinate"}, and the {@code parser} is the
 *           stage name ({@code "DependencyResolutionStage"} or {@code "BuildFileParseStage"}).
 *     </ul>
 *     Empty when every file parsed cleanly. With one deliberate exception, the build does not abort
 *     on per-file parse failures: the recipe still runs against whatever was successfully parsed.
 *     <p><b>Exception — MavenParser non-URI failures are fatal by design.</b> A {@code MavenParser}
 *     throw whose cause chain does not contain a {@code URISyntaxException} is rethrown rather than
 *     recorded, so unrelated MavenParser regressions surface instead of being silently downgraded.
 *     Only URI-class MavenParser failures fall back to {@code XmlParser} (and are recorded here);
 *     every other parser's batch throws are caught and recorded.
 * @param parsedFileCount Count of successfully parsed source files in the in-process LST path,
 *     excluding {@link org.openrewrite.tree.ParseError} stubs. {@code null} means the count was not
 *     measured, which is currently true for the Stage 0 plugin path where no in-process LST is
 *     built.
 *     <p>Use this with {@code parseFailures} and recipe results to classify LST-path outcomes:
 *     {@code 0} with failures means total parse failure; {@code 0} without failures means nothing
 *     was in scope; greater than {@code 0} with empty results means the recipe found nothing to
 *     change; greater than {@code 0} with non-empty results means the recipe made changes.
 * @param estimatedTimeSaved OpenRewrite's estimate of manual effort avoided by the run, summed
 *     across changed files. {@code null} means the value was not measured or could not be read;
 *     {@link Duration#ZERO} means the run completed and genuinely produced no estimated saving.
 * @param writeOutcome Per-file outcome from applying LST results to disk. Dry-run, plugin-only, and
 *     no-change runs use {@link WriteOutcome#EMPTY}.
 * @param executorAttempts Sanitized plugin/worker process attempts, including configuration source,
 *     observed worker heap when available, outcome, and bounded failure context.
 */
public record ExecutionDiagnostics(
        @Nullable UsedExecutionStage stageUsed,
        int resolvedJarCount,
        List<ParseFailure> parseFailures,
        @Nullable Integer parsedFileCount,
        @Nullable Duration estimatedTimeSaved,
        WriteOutcome writeOutcome,
        List<ExecutorAttempt> executorAttempts) {
    public static final ExecutionDiagnostics PLUGIN =
            new ExecutionDiagnostics(UsedExecutionStage.PLUGIN, 0);
    public static final ExecutionDiagnostics EMPTY = new ExecutionDiagnostics(null, 0);

    public ExecutionDiagnostics(@Nullable UsedExecutionStage stageUsed, int resolvedJarCount) {
        this(stageUsed, resolvedJarCount, List.of(), null, null, WriteOutcome.EMPTY, List.of());
    }

    public ExecutionDiagnostics withStageUsed(@Nullable UsedExecutionStage stageUsed) {
        return new ExecutionDiagnostics(
                stageUsed,
                resolvedJarCount,
                parseFailures,
                parsedFileCount,
                estimatedTimeSaved,
                writeOutcome,
                executorAttempts);
    }

    public ExecutionDiagnostics withResolvedJarCount(int resolvedJarCount) {
        return new ExecutionDiagnostics(
                stageUsed,
                resolvedJarCount,
                parseFailures,
                parsedFileCount,
                estimatedTimeSaved,
                writeOutcome,
                executorAttempts);
    }

    public ExecutionDiagnostics withParseFailures(List<ParseFailure> parseFailures) {
        return new ExecutionDiagnostics(
                stageUsed,
                resolvedJarCount,
                parseFailures,
                parsedFileCount,
                estimatedTimeSaved,
                writeOutcome,
                executorAttempts);
    }

    public ExecutionDiagnostics withParsedFileCount(@Nullable Integer parsedFileCount) {
        return new ExecutionDiagnostics(
                stageUsed,
                resolvedJarCount,
                parseFailures,
                parsedFileCount,
                estimatedTimeSaved,
                writeOutcome,
                executorAttempts);
    }

    public ExecutionDiagnostics withEstimatedTimeSaved(@Nullable Duration estimatedTimeSaved) {
        return new ExecutionDiagnostics(
                stageUsed,
                resolvedJarCount,
                parseFailures,
                parsedFileCount,
                estimatedTimeSaved,
                writeOutcome,
                executorAttempts);
    }

    public ExecutionDiagnostics withWriteOutcome(WriteOutcome writeOutcome) {
        return new ExecutionDiagnostics(
                stageUsed,
                resolvedJarCount,
                parseFailures,
                parsedFileCount,
                estimatedTimeSaved,
                writeOutcome,
                executorAttempts);
    }

    public ExecutionDiagnostics withExecutorAttempts(List<ExecutorAttempt> executorAttempts) {
        return new ExecutionDiagnostics(
                stageUsed,
                resolvedJarCount,
                parseFailures,
                parsedFileCount,
                estimatedTimeSaved,
                writeOutcome,
                executorAttempts);
    }
}
