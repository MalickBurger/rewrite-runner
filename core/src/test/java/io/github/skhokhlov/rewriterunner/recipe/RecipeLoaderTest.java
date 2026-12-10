package io.github.skhokhlov.rewriterunner.recipe;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.Recipe;
import org.openrewrite.SourceFile;
import org.openrewrite.internal.InMemoryLargeSourceSet;
import org.openrewrite.text.PlainText;
import org.openrewrite.text.PlainTextParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;

class RecipeLoaderTest {
    private static @Nullable Boolean unreadablePathsAreEnforceableCache = null;

    /**
     * Whether "make this unreadable" is actually enforceable here. False on Windows (whose ACLs
     * ignore the POSIX-style bits {@code File.setReadable} sets) and when running as root, which
     * bypasses permission checks entirely — in both cases a test that asserts an unreadable path is
     * rejected would pass or fail for the wrong reason, so it is disabled rather than weakened.
     */
    // NOTE(java-port): Kotlin `by lazy`; memoized once per JVM, retried if the probe setup throws.
    private static synchronized boolean unreadablePathsAreEnforceable() throws IOException {
        Boolean cached = unreadablePathsAreEnforceableCache;
        if (cached != null) {
            return cached;
        }
        Path probe = Files.createTempDirectory("rlt-perm-probe-");
        boolean value;
        try {
            probe.toFile().setReadable(false, false);
            value = !Files.isReadable(probe);
        } catch (Exception e) {
            value = false;
        } finally {
            probe.toFile().setReadable(true, false);
            deleteRecursively(probe);
        }
        unreadablePathsAreEnforceableCache = value;
        return value;
    }

    private Path tempDir = Path.of("");

    @BeforeEach
    void createTempDir() throws Exception {
        tempDir = Files.createTempDirectory("rlt-");
    }

    @AfterEach
    void deleteTempDir() {
        deleteRecursively(tempDir);
    }

    private final ExecutionContext ctx = new InMemoryExecutionContext(t -> {});

    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean ok = true;
        try (Stream<Path> walk = Files.walk(root)) {
            List<Path> paths = new ArrayList<>(walk.sorted(Comparator.reverseOrder()).toList());
            for (Path p : paths) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException e) {
                    ok = false;
                }
            }
        } catch (IOException | RuntimeException e) {
            ok = false;
        }
        return ok;
    }

    /**
     * Kotlin {@code runCatching { RecipeLoader(NoOpRunnerLogger).use { it.load(jars, name,
     * rewriteYaml) } }.exceptionOrNull()}.
     */
    private static @Nullable Throwable loadFailure(
            List<Path> recipeJars, String activeRecipeName, @Nullable Path rewriteYaml) {
        try (RecipeLoader loader = new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
            loader.load(recipeJars, activeRecipeName, rewriteYaml);
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    /** {@link #loadFailure(List, String, Path)} for the YAML-content overload. */
    private static @Nullable Throwable loadFailureWithYamlContent(
            List<Path> recipeJars, String activeRecipeName, @Nullable String rewriteYamlContent) {
        try (RecipeLoader loader = new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
            loader.load(recipeJars, activeRecipeName, rewriteYamlContent);
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    private static String orEmpty(@Nullable String s) {
        return s != null ? s : "";
    }

    // ─── AutoCloseable contract ───────────────────────────────────────────────

    @Test
    @DisplayName("close() is a no-op when no recipe JARs were loaded")
    void closeIsANoOpWhenNoRecipeJarsWereLoaded() {
        // Safety invariant: when no JARs are given the thread context classloader is used
        // and must NOT be closed.  close() must be harmless in this case.
        RecipeLoader loader = new RecipeLoader(NoOpRunnerLogger.INSTANCE);
        loader.load(List.of(), "org.openrewrite.FindSourceFiles", (Path) null);
        loader.close(); // must not throw
    }

    @Test
    @DisplayName("close() is idempotent")
    void closeIsIdempotent() {
        RecipeLoader loader = new RecipeLoader(NoOpRunnerLogger.INSTANCE);
        loader.load(List.of(), "org.openrewrite.FindSourceFiles", (Path) null);
        loader.close();
        loader.close(); // second call must not throw
    }

    // ─── Built-in recipe loading (no JAR) ────────────────────────────────────

    @Test
    @DisplayName("load returns a usable recipe when no recipe JARs are provided")
    void loadReturnsAUsableRecipeWhenNoRecipeJarsAreProvided() {
        Recipe recipe =
                new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                        .load(List.of(), "org.openrewrite.java.format.AutoFormat", (Path) null);
        assertNotNull(recipe, "load() should return a non-null recipe");
        assertEquals(
                "org.openrewrite.java.format.AutoFormat",
                recipe.getName(),
                "Recipe name should match the requested name");
    }

    @Test
    @DisplayName("recipe returned by load is executable without ClassNotFoundException")
    void recipeReturnedByLoadIsExecutableWithoutClassNotFoundException() {
        // Regression test: RecipeLoader previously closed the URLClassLoader immediately
        // after activateRecipes(), before the caller had a chance to run the recipe.
        // OpenRewrite recipes lazily load visitor inner-classes at execution time; closing
        // the class loader prematurely causes NoClassDefFoundError during recipe.run().
        //
        // This test uses a built-in recipe (no external JAR) and verifies the full
        // load → run cycle works.  The JAR-path is the critical path guarded by the fix
        // in RecipeLoader.load(): the URLClassLoader must NOT be closed before the caller
        // invokes the recipe.
        Recipe recipe =
                new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                        .load(List.of(), "org.openrewrite.FindSourceFiles", (Path) null);

        // Parse a simple plain-text file and run the recipe — this exercises visitor
        // class loading.  If the classloader had been closed too early this would throw.
        List<SourceFile> sourceFiles =
                new PlainTextParser()
                        .parse(ctx, "hello world")
                        .<SourceFile>map(
                                sf -> ((PlainText) sf).withSourcePath(Path.of("hello.txt")))
                        .toList();

        Throwable failure;
        try {
            recipe.run(new InMemoryLargeSourceSet(sourceFiles), ctx);
            failure = null;
        } catch (Throwable t) {
            failure = t;
        }

        // The recipe may or may not change files; what matters is that execution
        // completes without a class-loading exception.
        assertEquals(
                true,
                failure == null,
                "Recipe execution should complete without ClassNotFoundException: " + failure);
    }

    @Test
    @DisplayName("load with invalid recipe name throws IllegalArgumentException")
    void loadWithInvalidRecipeNameThrowsIllegalArgumentException() {
        Throwable failure;
        try {
            new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                    .load(List.of(), "com.example.recipe.ThatDefinitelyDoesNotExist", (Path) null);
            failure = null;
        } catch (Throwable t) {
            failure = t;
        }
        assertEquals(
                true, failure != null, "Loading a nonexistent recipe should throw an exception");
    }

    @Test
    @DisplayName(
            "load converts RecipeException to IllegalArgumentException when recipe is not in"
                    + " provided JARs")
    void loadConvertsRecipeExceptionToIllegalArgumentExceptionWhenRecipeIsNotInProvidedJars() {
        // Regression: when OpenRewrite's env.activateRecipes() throws RecipeException
        // (recipe name not found in the scanned JARs), RecipeLoader must convert it to
        // IllegalArgumentException so the CLI shows a clear, actionable error message
        // instead of "Unhandled exception: org.openrewrite.RecipeException".
        Throwable ex;
        try {
            new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                    .load(
                            List.of(),
                            "com.example.nonexistent.FakeRecipeThatDoesNotExist",
                            (Path) null);
            ex = null;
        } catch (Throwable t) {
            ex = t;
        }
        assertTrue(
                ex instanceof IllegalArgumentException,
                "Should throw IllegalArgumentException; got "
                        + (ex != null ? ex.getClass().getName() : null)
                        + ": "
                        + (ex != null ? ex.getMessage() : null));
        String msg = orEmpty(ex.getMessage());
        assertTrue(
                msg.toLowerCase(java.util.Locale.ROOT).contains("not found"),
                "Exception message should explain the recipe was not found: " + msg);
    }

    // ─── YAML content string overload ────────────────────────────────────────

    @Test
    @DisplayName("load with yaml content string activates composite recipe")
    void loadWithYamlContentStringActivatesCompositeRecipe() {
        String yamlContent =
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.FindTxtFiles
                recipeList:
                  - org.openrewrite.FindSourceFiles:
                      filePattern: "**/*.txt\"\
                """;

        Recipe recipe =
                new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                        .load(List.of(), "com.example.test.FindTxtFiles", yamlContent);

        assertNotNull(recipe);
        assertEquals("com.example.test.FindTxtFiles", recipe.getName());
    }

    @Test
    @DisplayName("load with null yaml content string falls back to classpath scan")
    void loadWithNullYamlContentStringFallsBackToClasspathScan() {
        Recipe recipe =
                new RecipeLoader(NoOpRunnerLogger.INSTANCE)
                        .load(List.of(), "org.openrewrite.FindSourceFiles", (String) null);
        assertNotNull(recipe);
    }

    // ─── Corrupt / unusable recipe JARs (issue #270) ─────────────────────────

    private static final String JAR_RECIPE_NAME = "com.example.test.PackagedInJar";

    private static String recipeYaml(String name) {
        return """
        ---
        type: specs.openrewrite.org/v1beta/recipe
        name: %NAME%
        displayName: Packaged in JAR
        description: Declarative recipe shipped inside a recipe JAR.
        recipeList:
          - org.openrewrite.FindSourceFiles:
              filePattern: "**/*.txt\"\
        """
                .replace("%NAME%", name);
    }

    private static Path writeRecipeJar(Path target) throws IOException {
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(target))) {
            out.putNextEntry(new JarEntry("META-INF/rewrite/test-recipes.yml"));
            out.write(recipeYaml(JAR_RECIPE_NAME).getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return target;
    }

    /**
     * Overwrite the compressed-data region of the single entry in {@code jar} with zeroes, leaving
     * its local header, the central directory and the end-of-central-directory record byte-for-byte
     * intact.
     *
     * <p>This is the corruption a partial overwrite produces, and it is the complement of
     * truncation: the ZIP tail — written last, and what {@code JarFile}'s constructor reads — still
     * describes a perfectly well-formed archive, so the damage is only observable by actually
     * reading entry data.
     *
     * <p>Verified empirically to raise {@code ZipException: invalid stored block lengths} on drain.
     * Not every mutation does: flipping the <i>first</i> byte of the deflate stream in this same
     * fixture still inflates cleanly, because {@code ZipFile} does not verify entry CRCs. Hence the
     * deterministic whole-region zeroing rather than a byte flip.
     */
    private static void corruptEntryData(Path jar) throws IOException {
        byte[] bytes = Files.readAllBytes(jar);
        // Local file header: 30 fixed bytes, then the name and extra fields.
        int dataStart = 30 + u16(bytes, 26) + u16(bytes, 28);
        int centralDirectory = -1;
        for (int i = bytes.length - 4; i >= 0; i--) {
            if (bytes[i] == (byte) 0x50
                    && bytes[i + 1] == (byte) 0x4B
                    && bytes[i + 2] == (byte) 0x01
                    && bytes[i + 3] == (byte) 0x02) {
                centralDirectory = i;
                break;
            }
        }
        if (centralDirectory < 0) {
            throw new IllegalStateException("no central directory file header found in " + jar);
        }
        for (int i = dataStart; i < centralDirectory; i++) {
            bytes[i] = 0;
        }
        Files.write(jar, bytes);
    }

    private static int u16(byte[] bytes, int at) {
        return (bytes[at] & 0xFF) | ((bytes[at + 1] & 0xFF) << 8);
    }

    @Test
    @DisplayName("load activates a declarative recipe packaged in a readable recipe JAR")
    void loadActivatesADeclarativeRecipePackagedInAReadableRecipeJar() throws Exception {
        // Positive control for the readability probe: a well-formed JAR must still load.
        Path jar = writeRecipeJar(tempDir.resolve("good-recipe.jar"));
        try (RecipeLoader loader = new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
            Recipe recipe = loader.load(List.of(jar), JAR_RECIPE_NAME, (Path) null);
            assertEquals(JAR_RECIPE_NAME, recipe.getName());
        }
    }

    @Test
    @DisplayName("load fails and names the file when a recipe JAR is truncated")
    void loadFailsAndNamesTheFileWhenARecipeJarIsTruncated() throws Exception {
        // Regression for #270: a truncated JAR in the recipe cache used to yield zero
        // recipes with no warning anywhere — upstream ClasspathScanningLoader swallows
        // the IOException — so the run failed with a misleading "recipe not found".
        Path jar = writeRecipeJar(tempDir.resolve("truncated-recipe.jar"));
        try (FileChannel channel = FileChannel.open(jar, StandardOpenOption.WRITE)) {
            channel.truncate(64);
        }

        Throwable ex = loadFailure(List.of(jar), JAR_RECIPE_NAME, null);

        assertNotNull(ex, "A truncated recipe JAR must fail the run, not load zero recipes");
        String msg = orEmpty(ex.getMessage());
        assertTrue(
                msg.contains("truncated-recipe.jar"),
                "Failure must name the offending JAR; got: " + msg);
        // Covers both downstream diagnoses, which name the requested recipe in this
        // exact form: the RecipeException conversion ("Recipe 'X' not found.") and the
        // unresolved-recipe check from #269 ("Recipe 'X' could not be fully resolved").
        assertTrue(
                !msg.contains("Recipe '" + JAR_RECIPE_NAME + "'"),
                "Failure must blame the corrupt JAR, not the recipe name; got: " + msg);
    }

    @Test
    @DisplayName("a corrupt JAR is blamed as such even when a rewrite.yaml composes its recipes")
    void aCorruptJarIsBlamedAsSuchEvenWhenARewriteYamlComposesItsRecipes() throws Exception {
        // Ordering guard for the #270 probe against the #269 unresolved-recipe check.
        // Both live in buildAndActivate — the probe at the top, the validation at the
        // bottom — and both are correct diagnoses of their own condition, so whichever
        // runs first decides what the user is told. A rewrite.yaml whose recipeList
        // references a recipe from a corrupt JAR would otherwise be reported as
        // "could not be fully resolved: <recipe> does not exist", blaming the recipe
        // names and never mentioning the unreadable file that actually caused it.
        Path jar = writeRecipeJar(tempDir.resolve("composed-recipe.jar"));
        try (FileChannel channel = FileChannel.open(jar, StandardOpenOption.WRITE)) {
            channel.truncate(64);
        }

        String composingYaml =
                """
                ---
                type: specs.openrewrite.org/v1beta/recipe
                name: com.example.test.NeedsTheJar
                displayName: Needs the JAR
                description: Composes a recipe that only the recipe JAR supplies.
                recipeList:
                  - %NAME%\
                """
                        .replace("%NAME%", JAR_RECIPE_NAME);

        Throwable ex =
                loadFailureWithYamlContent(
                        List.of(jar), "com.example.test.NeedsTheJar", composingYaml);

        assertNotNull(ex, "A corrupt recipe JAR must fail the run");
        String msg = orEmpty(ex.getMessage());
        assertTrue(
                msg.contains("composed-recipe.jar"),
                "Failure must name the unreadable JAR, not just the recipes it should have "
                        + "supplied; got: "
                        + msg);
        assertTrue(
                !msg.contains("could not be fully resolved"),
                "The corrupt JAR must be reported as the root cause, not as unresolved "
                        + "recipe names; got: "
                        + msg);
    }

    @Test
    @DisplayName("load fails when entry data is damaged but the central directory is intact")
    void loadFailsWhenEntryDataIsDamagedButTheCentralDirectoryIsIntact() throws Exception {
        // The JarFile constructor alone cannot see this: it reads the central directory,
        // which a partial overwrite leaves untouched. Only reading the recipe definitions
        // exposes it — and upstream's read is inside `catch (IOException ignored)`, so
        // without this check the JAR would again contribute zero recipes silently.
        Path jar = writeRecipeJar(tempDir.resolve("damaged-entry.jar"));
        corruptEntryData(jar);

        // Guard that this fixture exercises the drain rather than the constructor: if the
        // archive were structurally broken the constructor would throw and the test would
        // pass without proving anything about entry data.
        try (JarFile opened = new JarFile(jar.toFile())) {
            assertTrue(
                    Collections.list(opened.entries()).stream()
                            .anyMatch(it -> it.getName().endsWith("test-recipes.yml")),
                    "Fixture must keep the central directory intact so the entry is still listed");
        }

        Throwable ex = loadFailure(List.of(jar), JAR_RECIPE_NAME, null);

        assertNotNull(ex, "A JAR whose recipe definitions cannot be read must fail the run");
        assertTrue(
                orEmpty(ex.getMessage()).contains("damaged-entry.jar"),
                "Failure must name the damaged JAR; got: " + ex.getMessage());
    }

    @Test
    @DisplayName("load activates an imperative recipe from a readable class entry")
    void loadActivatesAnImperativeRecipeFromAReadableClassEntry() throws Exception {
        String name = "org.openrewrite.FindSourceFiles";
        String resource = name.replace('.', '/') + ".class";
        Path jar = tempDir.resolve("imperative.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry(resource));
            try (InputStream in =
                    Objects.requireNonNull(
                            getClass().getClassLoader().getResourceAsStream(resource))) {
                in.transferTo(out);
            }
            out.closeEntry();
        }
        try (RecipeLoader loader = new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
            assertEquals(name, loader.load(List.of(jar), name, (Path) null).getName());
        }
    }

    @Test
    @DisplayName("load rejects corrupt class data before activating an otherwise valid recipe")
    void loadRejectsCorruptClassDataBeforeActivatingAnOtherwiseValidRecipe() throws Exception {
        Path jar = tempDir.resolve("damaged-class.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            out.putNextEntry(new JarEntry("example/Unused.class"));
            byte[] data = new byte[256];
            for (int i = 0; i < data.length; i++) {
                data[i] = (byte) i;
            }
            out.write(data);
            out.closeEntry();
        }
        corruptEntryData(jar);
        Path good = writeRecipeJar(tempDir.resolve("good.jar"));
        IllegalArgumentException ex =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> {
                            try (RecipeLoader loader =
                                    new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
                                loader.load(List.of(good, jar), JAR_RECIPE_NAME, (Path) null);
                            }
                        });
        assertTrue(orEmpty(ex.getMessage()).contains("damaged-class.jar"));
        assertTrue(orEmpty(ex.getMessage()).contains("example/Unused.class"));
    }

    @Test
    @DisplayName("load rejects a recipe definition with a CRC mismatch even when it reads cleanly")
    void loadRejectsARecipeDefinitionWithACrcMismatchEvenWhenItReadsCleanly() throws Exception {
        Path jar = tempDir.resolve("bad-crc.jar");
        byte[] content = recipeYaml(JAR_RECIPE_NAME).getBytes(StandardCharsets.UTF_8);
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
            JarEntry entry = new JarEntry("META-INF/rewrite/test-recipes.yml");
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(content.length);
            CRC32 crc = new CRC32();
            crc.update(content);
            entry.setCrc(crc.getValue());
            out.putNextEntry(entry);
            out.write(content);
            out.closeEntry();
        }
        try (RecipeLoader loader = new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
            assertEquals(
                    JAR_RECIPE_NAME,
                    loader.load(List.of(jar), JAR_RECIPE_NAME, (Path) null).getName());
        }
        byte[] bytes = Files.readAllBytes(jar);
        byte[] original = "Declarative recipe".getBytes(StandardCharsets.UTF_8);
        int at = -1;
        for (int index = 0; index < bytes.length && at < 0; index++) {
            if (index + original.length <= bytes.length) {
                boolean all = true;
                for (int i = 0; i < original.length; i++) {
                    if (bytes[index + i] != original[i]) {
                        all = false;
                        break;
                    }
                }
                if (all) {
                    at = index;
                }
            }
        }
        if (at < 0) {
            throw new NoSuchElementException(
                    "Collection contains no element matching the predicate.");
        }
        bytes[at] = (byte) 'd';
        Files.write(jar, bytes);
        try (JarFile opened = new JarFile(jar.toFile());
                InputStream in = opened.getInputStream(opened.entries().nextElement())) {
            assertEquals(content.length, in.readAllBytes().length);
        }
        IllegalArgumentException ex =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> {
                            try (RecipeLoader loader =
                                    new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
                                loader.load(List.of(jar), JAR_RECIPE_NAME, (Path) null);
                            }
                        });
        assertTrue(orEmpty(ex.getMessage()).contains("bad-crc.jar"));
        assertTrue(orEmpty(ex.getMessage()).contains("CRC"));
    }

    @Test
    @DisplayName("load rejects an unreadable nested recipe directory")
    void loadRejectsAnUnreadableNestedRecipeDirectory() throws Exception {
        Assumptions.assumeTrue(unreadablePathsAreEnforceable());
        Path root = tempDir.resolve("exploded");
        Path nested = Files.createDirectories(root.resolve("META-INF/rewrite"));
        Files.writeString(nested.resolve("recipe.yml"), recipeYaml(JAR_RECIPE_NAME));
        nested.toFile().setReadable(false, false);
        try {
            IllegalArgumentException ex =
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> {
                                try (RecipeLoader loader =
                                        new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
                                    loader.load(List.of(root), JAR_RECIPE_NAME, (Path) null);
                                }
                            });
            assertTrue(orEmpty(ex.getMessage()).contains(root.toString()));
            assertTrue(orEmpty(ex.getMessage()).contains("Recipe classpath entry is unusable"));
        } finally {
            nested.toFile().setReadable(true, false);
        }
    }

    @Test
    @DisplayName("load checks recipe files beneath a symbolic link classpath root")
    void loadChecksRecipeFilesBeneathASymbolicLinkClasspathRoot() throws Exception {
        Assumptions.assumeTrue(unreadablePathsAreEnforceable());
        Path root = Files.createDirectories(tempDir.resolve("real-root/META-INF/rewrite"));
        Path yaml = root.resolve("recipe.yml");
        Files.writeString(yaml, recipeYaml(JAR_RECIPE_NAME));
        Path link =
                Files.createSymbolicLink(
                        tempDir.resolve("linked-root"), root.getParent().getParent());
        yaml.toFile().setReadable(false, false);
        try {
            IllegalArgumentException ex =
                    assertThrows(
                            IllegalArgumentException.class,
                            () -> {
                                try (RecipeLoader loader =
                                        new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
                                    loader.load(List.of(link), JAR_RECIPE_NAME, (Path) null);
                                }
                            });
            assertTrue(orEmpty(ex.getMessage()).contains("Recipe classpath entry is unusable"));
            assertTrue(orEmpty(ex.getMessage()).contains("linked-root"));
        } finally {
            yaml.toFile().setReadable(true, false);
        }
    }

    @Test
    @DisplayName("unusable caller supplied paths do not receive unconditional deletion advice")
    void unusableCallerSuppliedPathsDoNotReceiveUnconditionalDeletionAdvice() {
        Path missing = tempDir.resolve("caller-owned");
        IllegalArgumentException ex =
                assertThrows(
                        IllegalArgumentException.class,
                        () -> {
                            try (RecipeLoader loader =
                                    new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
                                loader.load(List.of(missing), JAR_RECIPE_NAME, (Path) null);
                            }
                        });
        assertTrue(orEmpty(ex.getMessage()).contains("Check the path and permissions"));
    }

    @Test
    @DisplayName("load fails and names the file when a recipe JAR path does not exist")
    void loadFailsAndNamesTheFileWhenARecipeJarPathDoesNotExist() {
        Path missing = tempDir.resolve("never-downloaded.jar");

        Throwable ex = loadFailure(List.of(missing), JAR_RECIPE_NAME, null);

        assertNotNull(ex, "A missing recipe JAR must fail the run");
        assertTrue(
                orEmpty(ex.getMessage()).contains("never-downloaded.jar"),
                "Failure must name the missing JAR; got: " + ex.getMessage());
    }

    @Test
    @DisplayName(
            "load fails and names the directory when an exploded classpath entry is unreadable")
    void loadFailsAndNamesTheDirectoryWhenAnExplodedClasspathEntryIsUnreadable() throws Exception {
        Assumptions.assumeTrue(unreadablePathsAreEnforceable());
        // A directory that exists but cannot be read is as unusable as a corrupt JAR:
        // upstream's Files.walk over it fails into `catch (IOException ignored)` and
        // contributes nothing. The probe must therefore check readability *before* it
        // short-circuits on isDirectory().
        Path dir = tempDir.resolve("unreadable-exploded");
        Path rewriteDir = dir.resolve("META-INF/rewrite");
        Files.createDirectories(rewriteDir);
        Files.writeString(rewriteDir.resolve("test-recipes.yml"), recipeYaml(JAR_RECIPE_NAME));
        dir.toFile().setReadable(false, false);

        try {
            Throwable ex = loadFailure(List.of(dir), JAR_RECIPE_NAME, null);

            assertNotNull(ex, "An unreadable classpath directory must fail the run");
            assertTrue(
                    orEmpty(ex.getMessage()).contains("unreadable-exploded"),
                    "Failure must name the unreadable directory; got: " + ex.getMessage());
        } finally {
            // Restore readability or afterEach cannot clean the temp directory up.
            dir.toFile().setReadable(true, false);
        }
    }

    @Test
    @DisplayName("load accepts a directory classpath entry")
    void loadAcceptsADirectoryClasspathEntry() throws Exception {
        // ClasspathScanningLoader supports directories of class files / resources,
        // so the readability probe must not reject them as "not an archive".
        Path dir = tempDir.resolve("exploded-recipe");
        Path rewriteDir = dir.resolve("META-INF/rewrite");
        Files.createDirectories(rewriteDir);
        Files.writeString(rewriteDir.resolve("test-recipes.yml"), recipeYaml(JAR_RECIPE_NAME));

        try (RecipeLoader loader = new RecipeLoader(NoOpRunnerLogger.INSTANCE)) {
            Recipe recipe = loader.load(List.of(dir), JAR_RECIPE_NAME, (Path) null);
            assertEquals(JAR_RECIPE_NAME, recipe.getName());
        }
    }
}
