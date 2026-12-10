package io.github.skhokhlov.rewriterunner.recipe;

import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;
import org.openrewrite.Recipe;
import org.openrewrite.RecipeException;
import org.openrewrite.Validated;
import org.openrewrite.config.ClasspathScanningLoader;
import org.openrewrite.config.Environment;
import org.openrewrite.config.YamlResourceLoader;

import java.io.ByteArrayInputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.zip.CRC32;

/**
 * Loads OpenRewrite recipes from recipe JARs and/or a {@code rewrite.yaml} declarative config.
 *
 * <p>Internally builds an OpenRewrite {@link org.openrewrite.config.Environment} that scans the
 * provided JARs (and, when no JARs are given, the tool's own classpath) for recipes, styles, and
 * categories. The {@link #load} method returns the activated {@link org.openrewrite.Recipe} ready
 * for execution by {@link RecipeRunner}.
 *
 * <h2>URLClassLoader lifecycle</h2>
 *
 * <p>{@code RecipeLoader} implements {@link AutoCloseable}. When recipe JARs are supplied, {@link
 * #load} creates a {@link URLClassLoader} over those JARs but intentionally <b>does not close
 * it</b> before returning — OpenRewrite visitor inner-classes are loaded lazily at {@link
 * org.openrewrite.Recipe#run} time, and closing the loader beforehand causes {@code
 * NoClassDefFoundError}.
 *
 * <p>Callers must close this {@code RecipeLoader} <b>after</b> recipe execution completes. Use
 * try-with-resources (Java) or {@code use {}} (Kotlin):
 *
 * <pre>{@code
 * RecipeLoader(logger).use { loader ->
 *     val recipe = loader.load(recipeJars, recipeName, rewriteYaml)
 *     recipe.run(sourceSet, ctx)   // visitor classes loaded here
 * }  // URLClassLoader closed here
 * }</pre>
 *
 * <p>When no recipe JARs are provided the thread context classloader is used and {@link #close} is
 * a no-op (the shared parent classloader must not be closed).
 */
public final class RecipeLoader implements AutoCloseable {
    /**
     * Property fragment upstream builds for a recipe-list (or precondition) entry: {@code <recipe
     * name>.recipeList[<index>] (in <source>)}.
     */
    private static final String RECIPE_LIST_ENTRY_PROPERTY = ".recipeList[";

    /** JAR path prefix under which upstream looks for declarative recipe definitions. */
    private static final String RECIPE_RESOURCE_PREFIX = "META-INF/rewrite/";

    // NOTE(java-port): Kotlin's kotlin.io.DEFAULT_BUFFER_SIZE (8 * 1024).
    private static final int DEFAULT_BUFFER_SIZE = 8 * 1024;

    private final RunnerLogger logger;

    private @Nullable URLClassLoader recipeClassLoader = null;

    public RecipeLoader(RunnerLogger logger) {
        this.logger = logger;
    }

    public RunnerLogger getLogger() {
        return logger;
    }

    /**
     * Close the {@link URLClassLoader} created over recipe JARs, freeing file descriptors and
     * allowing the JAR files to be garbage-collected.
     *
     * <p>Safe to call after the recipe returned by {@link #load} has finished executing.
     * Idempotent: subsequent calls are a no-op. When {@link #load} was called with an empty {@code
     * recipeJars} list this method is always a no-op (no classloader was created).
     */
    @Override
    public void close() {
        URLClassLoader loader = recipeClassLoader;
        if (loader != null) {
            try {
                loader.close();
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
        }
        recipeClassLoader = null;
    }

    /**
     * Build an OpenRewrite {@link Environment} from the given recipe JARs and optional
     * rewrite.yaml. Returns the activated {@link Recipe} ready for execution.
     *
     * @param rewriteYaml Path to the rewrite.yaml file, or {@code null} to rely solely on
     *     classpath-scanned recipes.
     */
    public Recipe load(List<Path> recipeJars, String activeRecipeName, @Nullable Path rewriteYaml) {
        @Nullable YamlSource yamlSource;
        if (rewriteYaml != null && Files.exists(rewriteYaml)) {
            logger.info("Loading rewrite.yaml: " + rewriteYaml);
            yamlSource =
                    new YamlSource(
                            () -> new FileInputStream(rewriteYaml.toFile()), rewriteYaml.toUri());
        } else {
            yamlSource = null;
        }
        return buildAndActivate(recipeJars, activeRecipeName, yamlSource);
    }

    /**
     * Overload that accepts raw YAML content as a {@link String} instead of a file path. Use this
     * when the {@code rewrite.yaml} content is already in memory and writing it to disk would be
     * unnecessary I/O.
     *
     * @param rewriteYamlContent Raw YAML string, or {@code null} to rely solely on
     *     classpath-scanned recipes.
     */
    public Recipe load(
            List<Path> recipeJars, String activeRecipeName, @Nullable String rewriteYamlContent) {
        @Nullable YamlSource yamlSource;
        if (rewriteYamlContent != null) {
            logger.info("Loading rewrite.yaml from string content");
            URI uri;
            try {
                uri = new URI("string:rewrite.yaml");
            } catch (URISyntaxException e) {
                throw Unchecked.rethrow(e);
            }
            yamlSource =
                    new YamlSource(
                            () ->
                                    new ByteArrayInputStream(
                                            rewriteYamlContent.getBytes(StandardCharsets.UTF_8)),
                            uri);
        } else {
            yamlSource = null;
        }
        return buildAndActivate(recipeJars, activeRecipeName, yamlSource);
    }

    // ─── Private helpers ──────────────────────────────────────────────────────

    // NOTE(java-port): Kotlin's `() -> InputStream`; the opener may throw a checked IOException.
    @FunctionalInterface
    private interface StreamOpener {
        InputStream open() throws IOException;
    }

    private record YamlSource(StreamOpener stream, URI uri) {}

    /**
     * Validate the supplied classpath before scanning or unresolved-recipe validation can
     * misdiagnose missing recipes. Upstream silently ignores archive and class-entry I/O errors.
     *
     * <p>Check archive structure plus the size and CRC of class files and recipe YAML using a
     * fixed-size buffer. Other resources are not decompressed. This checks storage integrity, not
     * class bytecode or YAML semantics, and does not change Aether's checksum policy. Exploded
     * directories must be traversable and their class/recipe files readable.
     */
    private void verifyReadableArchives(List<Path> recipeJars) {
        byte[] buffer = new byte[DEFAULT_BUFFER_SIZE];
        for (Path jar : new LinkedHashSet<>(recipeJars)) {
            @Nullable String problem = archiveProblem(jar, buffer);
            if (problem == null) {
                continue;
            }
            String message =
                    "Recipe classpath entry is unusable: "
                            + jar
                            + " ("
                            + problem
                            + "). Check the path and permissions. If this is a cached artifact,"
                            + " remove only the affected cached JAR and re-run to fetch a fresh"
                            + " copy; otherwise restore or rebuild the supplied classpath entry.";
            logger.error(message);
            throw new IllegalArgumentException(message);
        }
    }

    private @Nullable String archiveProblem(Path entry, byte[] buffer) {
        if (!Files.exists(entry)) {
            return "file does not exist";
        }
        if (!Files.isReadable(entry)) {
            return "file is not readable";
        }
        try {
            if (Files.isDirectory(entry)) {
                verifyDirectory(entry.toRealPath(), buffer);
            } else {
                if (!Files.isRegularFile(entry)) {
                    return "not a regular file or directory";
                }
                try (JarFile jar = new JarFile(entry.toFile())) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        JarEntry candidate = entries.nextElement();
                        if (candidate.isDirectory() || !isScannedResource(candidate.getName())) {
                            continue;
                        }
                        try {
                            CRC32 crc = new CRC32();
                            long size;
                            try (InputStream stream = jar.getInputStream(candidate)) {
                                size = drain(stream, buffer, crc);
                            }
                            if (size != candidate.getSize()
                                    || crc.getValue() != candidate.getCrc()) {
                                throw new IOException("entry size or CRC mismatch");
                            }
                        } catch (IOException e) {
                            throw new IOException(candidate.getName() + ": " + e.getMessage(), e);
                        }
                    }
                }
            }
            return null;
        } catch (IOException e) {
            return "not readable: "
                    + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        } catch (SecurityException e) {
            return "access or archive verification failed: "
                    + (e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
    }

    private void verifyDirectory(Path root, byte[] buffer) throws IOException {
        Files.walkFileTree(
                root,
                new SimpleFileVisitor<Path>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                            throws IOException {
                        // NOTE(java-port): Kotlin's `root.relativize(file).joinToString("/")`.
                        List<String> names = new ArrayList<>();
                        for (Path name : root.relativize(file)) {
                            names.add(name.toString());
                        }
                        String relative = String.join("/", names);
                        if (isScannedResource(relative)) {
                            if (!Files.isRegularFile(file)) {
                                throw new IOException("not a regular file: " + file);
                            }
                            try (InputStream it = Files.newInputStream(file)) {
                                drain(it, buffer);
                            }
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
    }

    private long drain(InputStream stream, byte[] buffer) throws IOException {
        return drain(stream, buffer, null);
    }

    private long drain(InputStream stream, byte[] buffer, @Nullable CRC32 crc) throws IOException {
        long size = 0L;
        while (true) {
            int count = stream.read(buffer);
            if (count < 0) {
                return size;
            }
            if (crc != null) {
                crc.update(buffer, 0, count);
            }
            size += count;
        }
    }

    private boolean isScannedResource(String name) {
        return name.endsWith(".class")
                || (name.startsWith(RECIPE_RESOURCE_PREFIX)
                        && (name.endsWith(".yml") || name.endsWith(".yaml")));
    }

    private Recipe buildAndActivate(
            List<Path> recipeJars, String activeRecipeName, @Nullable YamlSource yamlSource) {
        verifyReadableArchives(recipeJars);

        Properties props = new Properties();
        ClassLoader parentLoader = Thread.currentThread().getContextClassLoader();

        // When JARs are provided, create a URLClassLoader and store it so close() can
        // release it after recipe execution.  When no JARs are provided, fall back to the
        // thread context classloader — which must NOT be closed, so recipeClassLoader stays null.
        ClassLoader classLoader;
        if (!recipeJars.isEmpty()) {
            URL[] urls = new URL[recipeJars.size()];
            for (int i = 0; i < urls.length; i++) {
                try {
                    urls[i] = recipeJars.get(i).toUri().toURL();
                } catch (MalformedURLException e) {
                    throw Unchecked.rethrow(e);
                }
            }
            URLClassLoader urlClassLoader = new URLClassLoader(urls, parentLoader);
            recipeClassLoader = urlClassLoader;
            classLoader = urlClassLoader;
        } else {
            classLoader = parentLoader;
        }

        Environment.Builder builder = Environment.builder();

        // Scan each recipe JAR for OpenRewrite recipes/styles/categories.
        //
        // No try/catch here on purpose: the 4-arg ClasspathScanningLoader constructor only
        // stores lambdas and performs no I/O, so a guard around it would catch nothing —
        // the actual scan runs lazily inside Environment.activateRecipes(), well outside
        // any block we could wrap here. Unreadable archives are rejected up-front by
        // verifyReadableArchives() instead; see [verifyReadableArchives].
        for (Path jar : recipeJars) {
            logger.debug("Scanning recipe JAR: " + jar);
            builder.load(new ClasspathScanningLoader(jar, props, List.of(), classLoader));
        }

        // Scan the tool's own classpath for built-in recipes only when no recipe JARs are provided.
        // When recipe JARs are present their transitive deps already include all OpenRewrite core
        // jars, so a blanket classpath scan would register the same recipes twice and cause
        // duplicate-key errors in Environment.activateRecipes().
        // (Same reasoning as above: the 2-arg constructor performs no I/O either, so a
        // try/catch around it could never fire.)
        if (recipeJars.isEmpty()) {
            builder.load(new ClasspathScanningLoader(props, classLoader));
        }

        // Load rewrite.yaml if provided
        if (yamlSource != null) {
            try (InputStream stream = yamlSource.stream().open()) {
                builder.load(new YamlResourceLoader(stream, yamlSource.uri(), props, classLoader));
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
        }

        Environment env = builder.build();
        Recipe recipe;
        try {
            recipe = env.activateRecipes(activeRecipeName);
        } catch (RecipeException e) {
            throw new IllegalArgumentException(
                    "Recipe '"
                            + activeRecipeName
                            + "' not found. Verify the recipe name and that the correct recipe"
                            + " artifact is supplied via --recipe-artifact.",
                    e);
        }
        List<String> unresolved = unresolvedRecipeNames(recipe);
        if (!unresolved.isEmpty()) {
            throw new IllegalArgumentException(
                    "Recipe '"
                            + activeRecipeName
                            + "' could not be fully resolved: "
                            + String.join(", ", unresolved)
                            + " "
                            + (unresolved.size() == 1 ? "does" : "do")
                            + " not exist. Running only the steps that did resolve would silently"
                            + " produce an incomplete migration. Verify the recipe names and that"
                            + " every recipe JAR they need is supplied via --recipe-artifact.");
        }
        return recipe;
    }

    /**
     * Names of recipes that could not be resolved while initializing {@code recipe}.
     *
     * <p>{@code DeclarativeRecipe.initialize} does not fail on a recipe-list entry it cannot find;
     * it drops the entry and records a {@link org.openrewrite.Validated.Invalid} into the
     * validation state that {@link org.openrewrite.Recipe#validate} returns:
     *
     * <pre>{@code
     * invalid(name + ".recipeList[" + i + "] (in " + source + ")", recipeFqn, "recipe '…' …", null)
     * }</pre>
     *
     * <p>The unresolved name is therefore available structurally as {@link
     * org.openrewrite.Validated.Invalid#getInvalidValue}, with the property naming the entry it
     * came from — no message parsing, so the check does not drift when upstream rewords the text.
     * Note it is {@code invalidValue}, not {@code getValue()}, which throws on an {@code Invalid}.
     *
     * <p>Two properties of upstream this relies on:
     *
     * <ul>
     *   <li>Entries nested inside sub-recipes accumulate onto the <b>root</b> recipe's validation,
     *       because {@code initializeDeclarativeRecipe} re-initializes a sub-recipe through the
     *       outer instance. One {@link org.openrewrite.Recipe#validate} call therefore covers the
     *       whole list at any depth.
     *   <li>The same private helper initializes {@code preconditions} and hardcodes {@code
     *       .recipeList} in the property for both, so an unresolved precondition is reported here
     *       too — as it should be.
     * </ul>
     *
     * <p>Deliberately narrow: only unresolved recipes fail the load (proposed ADR 0011). The
     * companion {@code initialization} failure that accompanies a dropped entry, and unrelated
     * option validations, keep their existing non-fatal behaviour. Filtering on a {@link String}
     * invalid value also excludes {@code YamlResourceLoader}'s malformed-entry failure, which
     * shares the property shape but carries the offending YAML node rather than a recipe name.
     */
    private List<String> unresolvedRecipeNames(Recipe recipe) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (Validated.Invalid<Object> failure : recipe.validate().failures()) {
            if (!failure.getProperty().contains(RECIPE_LIST_ENTRY_PROPERTY)) {
                continue;
            }
            if (failure.getInvalidValue() instanceof String name) {
                names.add(name);
            }
        }
        return new ArrayList<>(names);
    }
}
