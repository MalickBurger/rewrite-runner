package io.github.skhokhlov.rewriterunner.testsupport;

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClasspathRoots;

import org.junit.platform.engine.TestTag;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Enforces the lane classification of compiled test classes before any lane runs.
 *
 * <p>Gradle invokes {@link #main} ahead of every {@code Test} task with the module's test class
 * directories and the lanes the module has a task for. Discovery goes through the JUnit Platform
 * launcher without tag filters, so every test class is checked even when {@code --tests} later
 * selects a single class. Test bodies are never executed.
 */
public final class TestLaneClassification {
    private static final List<String> LANES =
            List.of("integration", "worker", "real-plugin", "container");

    private TestLaneClassification() {}

    static void validateLaneClassification(String className, List<String> tags) {
        validateLaneClassification(className, tags, new LinkedHashSet<>(LANES));
    }

    static void validateLaneClassification(
            String className, List<String> tags, Set<String> availableLanes) {
        check(
                tags.stream().allMatch(LANES::contains),
                () ->
                        className
                                + " has unsupported lane tags "
                                + tags
                                + "; use exactly one of "
                                + LANES
                                + " or no tag for default tests");
        check(
                tags.stream().allMatch(availableLanes::contains),
                () ->
                        className
                                + " uses a lane without a task in this module; available lanes: "
                                + availableLanes);
        check(
                tags.size() <= 1,
                () -> className + " must belong to exactly one lane; found " + tags);
        check(
                !className.startsWith("io.github.skhokhlov.rewriterunner.integration.")
                        || tags.size() == 1,
                () ->
                        className
                                + " is an integration test class without a class-level @Tag lane"
                                + " annotation");
    }

    /**
     * Validate all compiled test classes before JUnit filters them, without running test bodies.
     */
    static void validateCompiledTestClasses(String classesDirs, Set<String> availableLanes) {
        Set<Path> roots =
                Arrays.stream(classesDirs.split(Pattern.quote(File.pathSeparator)))
                        .filter(entry -> !entry.isEmpty())
                        .map(Path::of)
                        .filter(Files::isDirectory)
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        if (roots.isEmpty()) {
            return;
        }
        Launcher launcher = LauncherFactory.create();
        LauncherDiscoveryRequest request =
                LauncherDiscoveryRequestBuilder.request()
                        .selectors(selectClasspathRoots(roots))
                        .build();
        TestPlan plan = launcher.discover(request);
        for (TestIdentifier engine : plan.getRoots()) {
            for (TestIdentifier testClass : plan.getChildren(engine)) {
                testClass
                        .getSource()
                        .filter(ClassSource.class::isInstance)
                        .map(ClassSource.class::cast)
                        .ifPresent(source ->
                                validateLaneClassification(
                                        source.getClassName(),
                                        testClass.getTags().stream().map(TestTag::getName).toList(),
                                        availableLanes));
            }
        }
    }

    /**
     * Entry point for the Gradle {@code validateTestLanes} task.
     *
     * @param args {@code [0]} path-separated test class directories; {@code [1]} comma-separated
     *     lanes that have a task in this module
     */
    public static void main(String[] args) {
        if (args.length != 2) {
            throw new IllegalArgumentException("usage: <classesDirs> <lanes>");
        }
        Set<String> availableLanes =
                Arrays.stream(args[1].split(",", -1))
                        .collect(Collectors.toCollection(LinkedHashSet::new));
        validateCompiledTestClasses(args[0], availableLanes);
    }

    private static void check(boolean condition, java.util.function.Supplier<String> message) {
        if (!condition) {
            throw new IllegalStateException(message.get());
        }
    }
}
