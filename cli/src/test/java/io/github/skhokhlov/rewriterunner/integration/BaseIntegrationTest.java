package io.github.skhokhlov.rewriterunner.integration;

import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.cli.RunCommand;

import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Shared helpers for CLI integration tests.
 *
 * <p>{@link #runCli} captures stdout/stderr and returns the exit code, mirroring how the
 * OpenRewrite test framework separates "before" input from "after" assertions — but at the CLI
 * boundary instead of the recipe API boundary.
 *
 * <p>{@link #writeFindAndReplaceRecipe} and {@link #writeRewriteYaml} write composite recipe YAML
 * files into a project directory for use in tests.
 *
 * <p>The fake wrapper scripts below are Java text blocks filled with {@code String.formatted}; the
 * templates contain no literal {@code %}, and every value is passed as an argument, so the output
 * is byte-identical to the original Kotlin raw strings.
 */
public abstract class BaseIntegrationTest {
    public static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows");

    public static final Set<PosixFilePermission> POSIX_EXECUTABLE =
            Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE);

    /**
     * Fully-qualified name of the sub-recipe the fake wrappers report as unresolvable. Shared with
     * the assertions so the marker text and the expectation cannot drift apart.
     */
    public static final String MISSING_SUB_RECIPE = "com.example.TotallyMissingRecipe";

    /** Kotlin's {@code File.deleteRecursively()}: best effort, never throws. */
    public static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try (Stream<Path> paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException e) {
                            ok[0] = false;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }

    public static CliResult runCli(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int exitCode =
                new CommandLine(new RunCommand())
                        .setOut(new PrintWriter(out, true))
                        .setErr(new PrintWriter(err, true))
                        .execute(args);
        return new CliResult(exitCode, out.toString(), err.toString());
    }

    /** Writes {@code text} to {@code path}, propagating any {@link IOException} unchanged. */
    public static void writeText(Path path, String text) {
        try {
            Files.writeString(path, text);
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    /** Reads {@code path} as UTF-8 text, propagating any {@link IOException} unchanged. */
    public static String readText(Path path) {
        try {
            return new String(Files.readAllBytes(path), java.nio.charset.StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    /**
     * Kotlin's {@code String.trimIndent()}: drops a blank first/last line, removes the common
     * leading whitespace of the non-blank lines and keeps every other character.
     */
    public static String trimIndent(String text) {
        String[] lines = text.split("\r\n|\n|\r", -1);
        int minIndent = Integer.MAX_VALUE;
        for (String line : lines) {
            if (!line.isBlank()) {
                minIndent = Math.min(minIndent, indentWidth(line));
            }
        }
        if (minIndent == Integer.MAX_VALUE) {
            minIndent = 0;
        }
        StringBuilder result = new StringBuilder();
        boolean first = true;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if ((i == 0 || i == lines.length - 1) && line.isBlank()) {
                continue;
            }
            if (!first) {
                result.append('\n');
            }
            result.append(line.length() <= minIndent ? "" : line.substring(minIndent));
            first = false;
        }
        return result.toString();
    }

    private static int indentWidth(String line) {
        int i = 0;
        while (i < line.length() && Character.isWhitespace(line.charAt(i))) {
            i++;
        }
        return i;
    }

    /** {@link #writeFindAndReplaceRecipe(Path, String, String, String)} with the default name. */
    public static void writeFindAndReplaceRecipe(Path dir, String find, String replace) {
        writeFindAndReplaceRecipe(dir, "com.example.integration.FindAndReplace", find, replace);
    }

    /**
     * Writes a {@code FindAndReplace} composite recipe to {@code rewrite.yaml} in this directory.
     *
     * <p>Uses a self-contained block so indentation is always correct regardless of the surrounding
     * call-site indentation level.
     */
    public static void writeFindAndReplaceRecipe(
            Path dir, String name, String find, String replace) {
        writeText(
                dir.resolve("rewrite.yaml"),
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: %1$s
                recipeList:
                  - org.openrewrite.text.FindAndReplace:
                      find: "%2$s"
                      replace: "%3$s"\
                """
                        .formatted(name, find, replace));
    }

    /**
     * Writes a composite recipe to {@code rewrite.yaml} with arbitrary {@code body} content.
     *
     * <p>{@code body} must be a YAML block sequence whose items start with {@code - } at column 0
     * (call {@link #trimIndent} on multi-line bodies before passing). The helper adds 2 spaces of
     * indentation so items align correctly under {@code recipeList:}.
     *
     * <p>Example:
     *
     * <pre>{@code
     * writeRewriteYaml(projectDir, "com.example.MyRecipe", trimIndent("""
     *     - org.openrewrite.properties.ChangePropertyValue:
     *         propertyKey: server.port
     *         newValue: "9090"
     * """));
     * }</pre>
     */
    public static void writeRewriteYaml(Path dir, String name, String body) {
        List<String> indentedLines = new ArrayList<>();
        for (String line : trimIndent(body).split("\r\n|\n|\r", -1)) {
            indentedLines.add("  " + line);
        }
        String indented = String.join("\n", indentedLines);
        writeText(
                dir.resolve("rewrite.yaml"),
                "---\ntype: specs.openrewrite.org/v1beta/recipe\nname: "
                        + name
                        + "\nrecipeList:\n"
                        + indented
                        + "\n");
    }

    private static void writeScript(Path script, String content) {
        writeText(script, content);
        if (!IS_WINDOWS) {
            try {
                Files.setPosixFilePermissions(script, POSIX_EXECUTABLE);
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
        }
    }

    /**
     * Writes a fake {@code gradlew} that simulates the OpenRewrite Gradle plugin for a single-line
     * change.
     *
     * <p>On {@code rewriteDryRun} → writes a unified-diff patch at {@code
     * build/reports/rewrite/rewrite.patch} and an exported {@code SourcesFileResults} data table.
     * On {@code rewriteRun} → overwrites {@code targetFile} with {@code newContent} and writes a
     * later data table. Every invocation appends the task name ({@code $1}) to {@code
     * wrapper-calls.log}. Exits 1 for any other argument.
     *
     * <p>{@code oldLine} / {@code newLine} are the single changed lines in the diff (no leading
     * {@code -}/{@code +}). {@code newContent} is the file content to write on {@code rewriteRun};
     * newlines are converted to {@code \n} escape sequences for the shell {@code printf} call.
     */
    public static void writeFakeGradlew(
            Path dir, String targetFile, String oldLine, String newLine, String newContent) {
        String printfContent = newContent.replace("\n", "\\n");
        writeScript(
                dir.resolve("gradlew"),
                """
                #!/bin/sh
                LOG="$(cd "$(dirname "$0")" && pwd)/wrapper-calls.log"
                if [ "$1" = "rewriteDryRun" ]; then
                  echo "$1" >> "$LOG"
                  mkdir -p build/reports/rewrite
                  cat > build/reports/rewrite/rewrite.patch <<'PATCH'
                diff --git a/%1$s b/%1$s
                --- a/%1$s
                +++ b/%1$s
                @@ -1 +1 @@
                -%2$s
                +%3$s
                PATCH
                  mkdir -p build/reports/rewrite/datatables/2024-01-01T00-00-00Z
                  cat > build/reports/rewrite/datatables/2024-01-01T00-00-00Z/org.openrewrite.table.SourcesFileResults.csv <<'CSV'
                sourcePath,estimatedTimeSaving
                %1$s,300
                CSV
                  exit 0
                fi
                if [ "$1" = "rewriteRun" ]; then
                  echo "$1" >> "$LOG"
                  mkdir -p build/reports/rewrite/datatables/2024-01-01T00-00-01Z
                  cat > build/reports/rewrite/datatables/2024-01-01T00-00-01Z/org.openrewrite.table.SourcesFileResults.csv <<'CSV'
                sourcePath,estimatedTimeSaving
                %1$s,420
                CSV
                  printf '%4$s' > %1$s
                  exit 0
                fi
                exit 1\
                """
                        .formatted(targetFile, oldLine, newLine, printfContent));
    }

    /**
     * Writes a fake {@code gradlew} that reproduces a plugin estimate source conflict: exported
     * {@code SourcesFileResults} tables exist but carry no per-row estimate, while plugin output
     * reports a positive {@code Estimate time saved} value.
     */
    public static void writeFakeGradlewWithHeaderOnlyDataTablesAndEstimate(
            Path dir,
            String targetFile,
            String oldLine,
            String newLine,
            String newContent,
            String estimate) {
        String printfContent = newContent.replace("\n", "\\n");
        writeScript(
                dir.resolve("gradlew"),
                """
                #!/bin/sh
                LOG="$(cd "$(dirname "$0")" && pwd)/wrapper-calls.log"
                if [ "$1" = "rewriteDryRun" ]; then
                  echo "$1" >> "$LOG"
                  mkdir -p build/reports/rewrite
                  cat > build/reports/rewrite/rewrite.patch <<'PATCH'
                diff --git a/%1$s b/%1$s
                --- a/%1$s
                +++ b/%1$s
                @@ -1 +1 @@
                -%2$s
                +%3$s
                PATCH
                  mkdir -p build/reports/rewrite/datatables/2024-01-01T00-00-00Z
                  cat > build/reports/rewrite/datatables/2024-01-01T00-00-00Z/org.openrewrite.table.SourcesFileResults.csv <<'CSV'
                sourcePath,estimatedTimeSaving
                CSV
                  echo "Estimate time saved: %5$s"
                  exit 0
                fi
                if [ "$1" = "rewriteRun" ]; then
                  echo "$1" >> "$LOG"
                  mkdir -p build/reports/rewrite/datatables/2024-01-01T00-00-01Z
                  cat > build/reports/rewrite/datatables/2024-01-01T00-00-01Z/org.openrewrite.table.SourcesFileResults.csv <<'CSV'
                sourcePath,estimatedTimeSaving
                CSV
                  echo "Estimate time saved: %5$s"
                  printf '%4$s' > %1$s
                  exit 0
                fi
                exit 1\
                """
                        .formatted(targetFile, oldLine, newLine, printfContent, estimate));
    }

    /**
     * Writes a fake {@code gradlew} that reproduces the upstream "missing sub-recipe" degradation
     * from #268: {@code rewriteDryRun} logs the validation errors at ERROR, still writes a real
     * patch, and <b>exits 0</b>.
     *
     * <p>The literals below are the exact strings emitted by {@code DeclarativeRecipe}
     * (rewrite-core) and {@code DefaultProjectParser} (rewrite-gradle-plugin) for a {@code
     * recipeList} entry that is not on the plugin's classpath. {@code rewriteRun} remains
     * functional on purpose: if Stage 0 ever stops failing on these markers, the apply goal runs
     * and {@code wrapper-calls.log} records it.
     */
    public static void writeFakeGradlewWithUnresolvedSubRecipe(
            Path dir, String targetFile, String oldLine, String newLine, String newContent) {
        String printfContent = newContent.replace("\n", "\\n");
        writeScript(
                dir.resolve("gradlew"),
                """
                #!/bin/sh
                LOG="$(cd "$(dirname "$0")" && pwd)/wrapper-calls.log"
                if [ "$1" = "rewriteDryRun" ]; then
                  echo "$1" >> "$LOG"
                  mkdir -p build/reports/rewrite
                  cat > build/reports/rewrite/rewrite.patch <<'PATCH'
                diff --git a/%1$s b/%1$s
                --- a/%1$s
                +++ b/%1$s
                @@ -1 +1 @@
                -%2$s
                +%3$s
                PATCH
                  echo "Recipe validation error in com.example.Composite for property com.example.Composite.recipeList[1]: recipe '%5$s' does not exist."
                  echo "Recipe validation errors detected as part of one or more activeRecipe(s). Execution will continue regardless."
                  exit 0
                fi
                if [ "$1" = "rewriteRun" ]; then
                  echo "$1" >> "$LOG"
                  printf '%4$s' > %1$s
                  exit 0
                fi
                exit 1\
                """
                        .formatted(
                                targetFile, oldLine, newLine, printfContent, MISSING_SUB_RECIPE));
    }

    /**
     * Writes a fake {@code gradlew} that validates the generated init script contains every {@code
     * requiredExclusions} entry before simulating a single-file plugin change.
     */
    public static void writeFakeGradlewWithExclusionChecks(
            Path dir,
            String targetFile,
            String oldLine,
            String newLine,
            String newContent,
            List<String> requiredExclusions) {
        String printfContent = newContent.replace("\n", "\\n");
        List<String> checkList = new ArrayList<>();
        for (String exclusion : requiredExclusions) {
            checkList.add(
                    "grep -F 'exclusion(\""
                            + exclusion
                            + "\")' \"$init_script\" >/dev/null || "
                            + "{ echo \"missing Gradle exclusion: "
                            + exclusion
                            + "\" 1>&2; exit 2; }");
        }
        String checks = String.join("; ", checkList);
        writeScript(
                dir.resolve("gradlew"),
                """
                #!/bin/sh
                LOG="$(cd "$(dirname "$0")" && pwd)/wrapper-calls.log"
                init_script=""
                previous=""
                for arg in "$@"; do
                  if [ "$previous" = "--init-script" ]; then
                    init_script="$arg"
                  fi
                  previous="$arg"
                done
                if [ "$1" = "rewriteDryRun" ]; then
                  if [ -z "$init_script" ]; then
                    exit 2
                  fi
                  %5$s
                  echo "$1" >> "$LOG"
                  mkdir -p build/reports/rewrite
                  cat > build/reports/rewrite/rewrite.patch <<'PATCH'
                diff --git a/%1$s b/%1$s
                --- a/%1$s
                +++ b/%1$s
                @@ -1 +1 @@
                -%2$s
                +%3$s
                PATCH
                  exit 0
                fi
                if [ "$1" = "rewriteRun" ]; then
                  if [ -z "$init_script" ]; then
                    exit 2
                  fi
                  %5$s
                  echo "$1" >> "$LOG"
                  printf '%4$s' > %1$s
                  exit 0
                fi
                exit 1\
                """
                        .formatted(targetFile, oldLine, newLine, printfContent, checks));
    }

    /**
     * Writes a simplified fake {@code mvnw} for non-JVM plugin-first tests.
     *
     * <p>Detects the goal suffix ({@code :dryRun} / {@code :run}), logs {@code dryRun} or {@code
     * run} to {@code wrapper-calls.log}, extracts {@code -DreportOutputDirectory=<dir>}, and on
     * {@code dryRun} writes a unified-diff patch and exported {@code SourcesFileResults} table
     * there; on {@code run} overwrites {@code targetFile} with {@code newContent} and writes a
     * later data table.
     *
     * <p>Does <b>not</b> validate Maven flag details — see {@code
     * PluginFirstIntegrationTest.writeFakeMvnwWithProtocolChecks} for that level of protocol
     * verification.
     */
    public static void writeFakeMvnwSimple(
            Path dir, String targetFile, String oldLine, String newLine, String newContent) {
        String printfContent = newContent.replace("\n", "\\n");
        writeScript(
                dir.resolve("mvnw"),
                """
                #!/bin/sh
                LOG="$(cd "$(dirname "$0")" && pwd)/wrapper-calls.log"

                goal=""
                report_dir=""

                for arg in "$@"; do
                  case "$arg" in
                    *:dryRun) goal=dryRun ;;
                    *:run)    goal=run ;;
                    -DreportOutputDirectory=*) report_dir="${arg#-DreportOutputDirectory=}" ;;
                  esac
                done

                if [ -n "$goal" ]; then
                  echo "$goal" >> "$LOG"
                fi

                if [ "$goal" = "dryRun" ] && [ -n "$report_dir" ]; then
                  mkdir -p "$report_dir"
                  cat > "$report_dir/rewrite.patch" <<'PATCH'
                diff --git a/%1$s b/%1$s
                --- a/%1$s
                +++ b/%1$s
                @@ -1 +1 @@
                -%2$s
                +%3$s
                PATCH
                  mkdir -p "$report_dir/datatables/2024-01-01T00-00-00Z"
                  cat > "$report_dir/datatables/2024-01-01T00-00-00Z/org.openrewrite.table.SourcesFileResults.csv" <<'CSV'
                sourcePath,estimatedTimeSaving
                %1$s,300
                CSV
                  exit 0
                fi

                if [ "$goal" = "run" ]; then
                  if [ -n "$report_dir" ]; then
                    mkdir -p "$report_dir/datatables/2024-01-01T00-00-01Z"
                    cat > "$report_dir/datatables/2024-01-01T00-00-01Z/org.openrewrite.table.SourcesFileResults.csv" <<'CSV'
                sourcePath,estimatedTimeSaving
                %1$s,420
                CSV
                  fi
                  printf '%4$s' > %1$s
                  exit 0
                fi

                exit 1\
                """
                        .formatted(targetFile, oldLine, newLine, printfContent));
    }

    /**
     * Writes a fake {@code mvnw} that reproduces Maven's full estimate source chain conflict: both
     * exported data-table locations exist but carry no per-row estimate, while plugin output
     * reports a positive {@code Estimate time saved} value.
     */
    public static void writeFakeMvnwWithHeaderOnlyDataTablesAndEstimate(
            Path dir,
            String targetFile,
            String oldLine,
            String newLine,
            String newContent,
            String estimate) {
        String printfContent = newContent.replace("\n", "\\n");
        writeScript(
                dir.resolve("mvnw"),
                """
                #!/bin/sh
                LOG="$(cd "$(dirname "$0")" && pwd)/wrapper-calls.log"

                goal=""
                report_dir=""

                for arg in "$@"; do
                  case "$arg" in
                    *:dryRun) goal=dryRun ;;
                    *:run)    goal=run ;;
                    -DreportOutputDirectory=*) report_dir="${arg#-DreportOutputDirectory=}" ;;
                  esac
                done

                if [ -n "$goal" ]; then
                  echo "$goal" >> "$LOG"
                fi

                if [ "$goal" = "dryRun" ] && [ -n "$report_dir" ]; then
                  mkdir -p "$report_dir"
                  cat > "$report_dir/rewrite.patch" <<'PATCH'
                diff --git a/%1$s b/%1$s
                --- a/%1$s
                +++ b/%1$s
                @@ -1 +1 @@
                -%2$s
                +%3$s
                PATCH
                  mkdir -p "$report_dir/datatables/2024-01-01T00-00-00Z"
                  cat > "$report_dir/datatables/2024-01-01T00-00-00Z/org.openrewrite.table.SourcesFileResults.csv" <<'CSV'
                sourcePath,estimatedTimeSaving
                CSV
                  mkdir -p target/rewrite/datatables/2024-01-01T00-00-00Z
                  cat > target/rewrite/datatables/2024-01-01T00-00-00Z/org.openrewrite.table.SourcesFileResults.csv <<'CSV'
                sourcePath,estimatedTimeSaving
                CSV
                  echo "Estimate time saved: %5$s"
                  exit 0
                fi

                if [ "$goal" = "run" ]; then
                  if [ -n "$report_dir" ]; then
                    mkdir -p "$report_dir/datatables/2024-01-01T00-00-01Z"
                    cat > "$report_dir/datatables/2024-01-01T00-00-01Z/org.openrewrite.table.SourcesFileResults.csv" <<'CSV'
                sourcePath,estimatedTimeSaving
                CSV
                  fi
                  mkdir -p target/rewrite/datatables/2024-01-01T00-00-01Z
                  cat > target/rewrite/datatables/2024-01-01T00-00-01Z/org.openrewrite.table.SourcesFileResults.csv <<'CSV'
                sourcePath,estimatedTimeSaving
                CSV
                  echo "Estimate time saved: %5$s"
                  printf '%4$s' > %1$s
                  exit 0
                fi

                exit 1\
                """
                        .formatted(targetFile, oldLine, newLine, printfContent, estimate));
    }

    /**
     * Writes a fake {@code mvnw} that validates {@code -Drewrite.exclusions=} contains all {@code
     * requiredExclusions} before simulating a single-file plugin change.
     */
    public static void writeFakeMvnwWithExclusionChecks(
            Path dir,
            String targetFile,
            String oldLine,
            String newLine,
            String newContent,
            List<String> requiredExclusions) {
        String printfContent = newContent.replace("\n", "\\n");
        List<String> checkList = new ArrayList<>();
        for (String exclusion : requiredExclusions) {
            checkList.add(
                    "echo \"$exclusions\" | grep -F '"
                            + exclusion
                            + "' >/dev/null || "
                            + "{ echo \"missing Maven exclusion: "
                            + exclusion
                            + " in $exclusions\" 1>&2; exit 2; }");
        }
        String checks = String.join("; ", checkList);
        writeScript(
                dir.resolve("mvnw"),
                """
                #!/bin/sh
                LOG="$(cd "$(dirname "$0")" && pwd)/wrapper-calls.log"

                goal=""
                report_dir=""
                exclusions=""

                for arg in "$@"; do
                  case "$arg" in
                    *:dryRun) goal=dryRun ;;
                    *:run)    goal=run ;;
                    -DreportOutputDirectory=*) report_dir="${arg#-DreportOutputDirectory=}" ;;
                    -Drewrite.exclusions=*) exclusions="${arg#-Drewrite.exclusions=}" ;;
                  esac
                done

                if [ -n "$goal" ]; then
                  echo "$goal" >> "$LOG"
                fi

                if [ "$goal" = "dryRun" ] && [ -n "$report_dir" ]; then
                  %5$s
                  mkdir -p "$report_dir"
                  cat > "$report_dir/rewrite.patch" <<'PATCH'
                diff --git a/%1$s b/%1$s
                --- a/%1$s
                +++ b/%1$s
                @@ -1 +1 @@
                -%2$s
                +%3$s
                PATCH
                  exit 0
                fi

                if [ "$goal" = "run" ]; then
                  %5$s
                  printf '%4$s' > %1$s
                  exit 0
                fi

                exit 1\
                """
                        .formatted(targetFile, oldLine, newLine, printfContent, checks));
    }

    /**
     * Writes a fake {@code mvnw} that validates the Maven flag protocol on top of the simple
     * dry-run/run behaviour, asserting that MavenPluginStrategy sends:
     *
     * <ul>
     *   <li>the unprefixed {@code -DreportOutputDirectory=} (not {@code
     *       -Drewrite.reportOutputDirectory=}), and
     *   <li>{@code -Drewrite.runPerSubmodule=false}.
     *   <li>{@code -Drewrite.exportDatatables=true}.
     * </ul>
     *
     * <p>A regression to the wrong flag format makes the wrapper exit 2. Patch paths and content
     * are derived from {@code targetFile}/{@code oldLine}/{@code newLine}/{@code newContent} so the
     * asserted file tracks the scenario layout instead of being hard-coded.
     */
    public static void writeFakeMvnwWithProtocolChecks(
            Path dir, String targetFile, String oldLine, String newLine, String newContent) {
        String printfContent = newContent.replace("\n", "\\n");
        writeScript(
                dir.resolve("mvnw"),
                """
                #!/bin/sh
                LOG="$(cd "$(dirname "$0")" && pwd)/wrapper-calls.log"

                goal=""
                report_dir=""
                has_run_per_submodule=0
                has_export_datatables=0
                has_wrong_prefix=0
                has_unprefixed=0

                for arg in "$@"; do
                  case "$arg" in
                    *:dryRun)
                      if [ -z "$goal" ]; then goal=dryRun; fi
                      ;;
                    *:run)
                      if [ -z "$goal" ]; then goal=run; fi
                      ;;
                    -DreportOutputDirectory=*)
                      report_dir="${arg#-DreportOutputDirectory=}"
                      has_unprefixed=1
                      ;;
                    -Drewrite.reportOutputDirectory=*)
                      has_wrong_prefix=1
                      ;;
                    -Drewrite.runPerSubmodule=false)
                      has_run_per_submodule=1
                      ;;
                    -Drewrite.exportDatatables=true)
                      has_export_datatables=1
                      ;;
                  esac
                done

                if [ -n "$goal" ]; then
                  echo "$goal" >> "$LOG"
                fi

                if [ "$has_wrong_prefix" = "1" ]; then
                  echo "FAIL: prefixed -Drewrite.reportOutputDirectory must not be used" 1>&2
                  exit 2
                fi
                if [ "$has_unprefixed" = "0" ]; then
                  echo "FAIL: -DreportOutputDirectory missing" 1>&2
                  exit 2
                fi
                if [ "$has_run_per_submodule" = "0" ]; then
                  echo "FAIL: -Drewrite.runPerSubmodule=false missing" 1>&2
                  exit 2
                fi
                if [ "$has_export_datatables" = "0" ]; then
                  echo "FAIL: -Drewrite.exportDatatables=true missing" 1>&2
                  exit 2
                fi

                if [ "$goal" = "dryRun" ]; then
                  mkdir -p "$report_dir"
                  cat > "$report_dir/rewrite.patch" <<'PATCH'
                diff --git a/%1$s b/%1$s
                --- a/%1$s
                +++ b/%1$s
                @@ -1 +1 @@
                -%2$s
                +%3$s
                PATCH
                  mkdir -p "$report_dir/datatables/2024-01-01T00-00-00Z"
                  cat > "$report_dir/datatables/2024-01-01T00-00-00Z/org.openrewrite.table.SourcesFileResults.csv" <<'CSV'
                sourcePath,estimatedTimeSaving
                %1$s,300
                CSV
                  exit 0
                fi

                if [ "$goal" = "run" ]; then
                  if [ -n "$report_dir" ]; then
                    mkdir -p "$report_dir/datatables/2024-01-01T00-00-01Z"
                    cat > "$report_dir/datatables/2024-01-01T00-00-01Z/org.openrewrite.table.SourcesFileResults.csv" <<'CSV'
                sourcePath,estimatedTimeSaving
                %1$s,420
                CSV
                  fi
                  printf '%4$s' > %1$s
                  exit 0
                fi

                exit 1\
                """
                        .formatted(targetFile, oldLine, newLine, printfContent));
    }

    /**
     * Writes a minimal wrapper script (gradlew or mvnw) that exits 1 for every invocation.
     *
     * <p>Used in stage-1 failure tests where the build tool must be present but must not produce
     * any classpath output, forcing the LST pipeline to fall through to later stages. Uses {@link
     * File#setExecutable} which works on all platforms (unlike POSIX permissions).
     */
    public static void writeFakeExitOneWrapper(Path dir, String name) {
        File script = dir.resolve(name).toFile();
        writeText(script.toPath(), "#!/bin/sh\nexit 1\n");
        script.setExecutable(true);
    }
}
