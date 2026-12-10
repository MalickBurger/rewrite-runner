package io.github.skhokhlov.rewriterunner.plugin;

import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Internal API: not part of the supported library surface. */
public final class PluginOutputReader {
    private static final Pattern ESTIMATE_LINE =
            Pattern.compile("Estimate time saved:\\s*([0-9hmsHMS ]+)");
    private static final Pattern DURATION_PART = Pattern.compile("(\\d+)\\s*([hmsHMS])");

    /**
     * {@code recipe '<fqn>' does not exist.} — emitted by {@code DeclarativeRecipe.initialize}
     * (rewrite-core) for every entry of a declarative recipe's {@code recipeList} that is not on
     * the classpath. The plugins log it at ERROR and, because {@code failOnInvalidActiveRecipes}
     * defaults to {@code false}, carry on and exit 0 having run only the entries they could
     * resolve.
     */
    private static final Pattern MISSING_SUB_RECIPE =
            Pattern.compile("recipe '([^']+)' does not exist\\.");

    /**
     * {@code Recipe(s) not found: %s} — thrown by {@code Environment.activateRecipes}
     * (rewrite-core) with a comma-separated list of names. The following {@code Did you mean: %s}
     * line carries <i>suggestions</i>, which must never be reported as unresolved; anchoring on
     * this literal keeps them out.
     */
    private static final Pattern RECIPES_NOT_FOUND =
            Pattern.compile("Recipe\\(s\\) not found:[ \\t]*(.+)");

    /**
     * A validation failure that need not be a resolution gap. This literal appears verbatim in
     * {@code AbstractRewriteBaseRunMojo} (rewrite-maven-plugin) and {@code DefaultProjectParser}
     * (rewrite-gradle-plugin), and is only ever logged when a validation actually failed, so it
     * cannot be produced by a healthy run. Invalid recipe options can also trigger it; without a
     * missing-name marker, report validation failure rather than guessing its cause.
     *
     * <p>{@code No recipes were activated.} was <b>deliberately not</b> included. It is a genuine
     * upstream marker, but it adds no detection here — rewrite-runner always passes an active
     * recipe, and an unknown recipe <i>name</i> hard-fails with a non-zero exit that already falls
     * through — while it does introduce a false positive: {@code gradlew rewriteDryRun} matches
     * that task in every project that has it, so a repository whose own build applies the rewrite
     * plugin to subprojects without configuring {@code activeRecipe} would log it on each such
     * subproject and permanently lose Stage 0. A Stage 0 run that activates nothing and reports no
     * changes is issue #181's subject, not this one.
     */
    private static final String VALIDATION_ERRORS_MARKER =
            "Recipe validation errors detected as part of one or more activeRecipe(s).";

    private PluginOutputReader() {}

    /**
     * Decides whether captured plugin output shows that Stage 0 failed to resolve every recipe it
     * was asked to run — including a sub-recipe named inside a requested declarative recipe's
     * {@code recipeList}, which upstream reports at ERROR and then survives with exit code 0.
     *
     * <p>The caller must treat a non-null result as a stage failure even when the plugin also
     * produced patches: a partially initialized recipe emits real diffs for the entries it could
     * resolve, so "diffs exist" is not evidence that the whole recipe ran.
     *
     * <p>Matching is anchored on exact upstream strings, which couples it to the pinned plugin
     * versions in {@code gradle/libs.versions.toml}. That is deliberate — loose matching would trip
     * on ordinary verbose build output (Gradle runs with {@code -i}).
     *
     * @param output Combined stdout/stderr captured from the plugin invocation.
     * @param action Human-readable label for the invocation (e.g. {@code Maven rewrite:dryRun}),
     *     used to attribute the failure when both build tools are tried in turn.
     * @return A failure reason naming unresolved recipes when available, otherwise reporting
     *     validation errors; {@code null} when neither kind of failure marker is present.
     */
    public static @Nullable String unresolvedRecipeFailure(String output, String action) {
        List<String> names = unresolvedRecipeNames(output);
        if (names.isEmpty() && !output.contains(VALIDATION_ERRORS_MARKER)) {
            return null;
        }
        if (names.isEmpty()) {
            return action + " exited 0 but reported recipe validation errors";
        } else {
            return action + " exited 0 but did not resolve recipe(s): " + String.join(", ", names);
        }
    }

    private static List<String> unresolvedRecipeNames(String output) {
        List<String> all = new ArrayList<>();
        Matcher fromValidation = MISSING_SUB_RECIPE.matcher(output);
        while (fromValidation.find()) {
            all.add(fromValidation.group(1));
        }
        Matcher fromNotFound = RECIPES_NOT_FOUND.matcher(output);
        while (fromNotFound.find()) {
            for (String name : fromNotFound.group(1).split(Pattern.quote(","), -1)) {
                all.add(name.strip());
            }
        }
        LinkedHashSet<String> distinct = new LinkedHashSet<>();
        for (String name : all) {
            if (!name.isEmpty()) {
                distinct.add(name);
            }
        }
        return new ArrayList<>(distinct);
    }

    public static @Nullable Duration estimatedTimeSaved(String output) {
        String estimate = null;
        Matcher matcher = ESTIMATE_LINE.matcher(output);
        while (matcher.find()) {
            estimate = matcher.group(1);
        }
        if (estimate == null) {
            return null;
        }
        return parseEstimate(estimate);
    }

    private static @Nullable Duration parseEstimate(String estimate) {
        List<MatchResult> parts = new ArrayList<>();
        Matcher matcher = DURATION_PART.matcher(estimate);
        while (matcher.find()) {
            parts.add(matcher.toMatchResult());
        }
        if (parts.isEmpty()) {
            return null;
        }

        String leftover = DURATION_PART.matcher(estimate).replaceAll("").strip();
        if (!leftover.isEmpty()) {
            return null;
        }

        Duration total = Duration.ZERO;
        for (MatchResult match : parts) {
            long amount;
            try {
                amount = Long.parseLong(match.group(1));
            } catch (NumberFormatException e) {
                return null;
            }
            switch (match.group(2).toLowerCase(Locale.ROOT)) {
                case "h" -> total = total.plusHours(amount);
                case "m" -> total = total.plusMinutes(amount);
                case "s" -> total = total.plusSeconds(amount);
                default -> {
                    return null;
                }
            }
        }
        return total;
    }
}
