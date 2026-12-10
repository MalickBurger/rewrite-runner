package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.openrewrite.SourceFile;
import org.openrewrite.java.marker.JavaVersion;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Verifies that {@link LstBuilder} detects Java versions <b>per submodule</b> in multi-module Maven
 * and Gradle projects.
 *
 * <p>In a multi-module build, each submodule can independently declare its Java source/target
 * version. A file inside {@code module-a} must receive the marker derived from {@code
 * module-a/pom.xml} (or {@code module-a/build.gradle}), not from the root build descriptor.
 *
 * <p>Walk-up semantics tested here:
 *
 * <ul>
 *   <li>Nearest ancestor build file with an explicit version wins.
 *   <li>A build file that exists but carries no explicit version is skipped; the walk continues
 *       upward (enabling submodule → parent inheritance).
 *   <li>Files in the project root always pick up the root build file's version.
 *   <li>Single-module projects remain unaffected (backward compatibility).
 * </ul>
 */
class MultiModuleJavaVersionTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void createProjectDir() throws Exception {
        projectDir = Files.createTempDirectory("mmjvt-");
    }

    @AfterEach
    void deleteProjectDir() {
        deleteRecursively(projectDir);
    }

    private final ProjectBuildStage failingBuildTool =
            new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                @Override
                public @Nullable List<Path> extractClasspath(Path projectDir) {
                    return null;
                }
            };

    private LstBuilder lstBuilder() {
        DependencyResolutionStage noOpDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        return null;
                    }
                };
        return new LstBuilder(
                NoOpRunnerLogger.INSTANCE,
                projectDir.resolve("cache"),
                new ToolConfig(NoOpRunnerLogger.INSTANCE),
                failingBuildTool,
                noOpDepStage);
    }

    /**
     * Builds the LST for all {@code .java} files under {@link #projectDir} and returns a map from
     * simple file name to its {@link JavaVersion} marker.
     */
    private Map<String, JavaVersion> buildAndGetVersionsPerFile() {
        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        Map<String, JavaVersion> versions = new LinkedHashMap<>();
        for (SourceFile it : sources) {
            if (it.getSourcePath().toString().endsWith(".java")) {
                versions.put(
                        it.getSourcePath().getFileName().toString(),
                        it.getMarkers()
                                .findFirst(JavaVersion.class)
                                .orElseThrow(() ->
                                        new AssertionError(
                                                "JavaVersion marker missing on "
                                                        + it.getSourcePath())));
            }
        }
        return versions;
    }

    /** Writes a minimal Maven pom.xml with an optional explicit Java release version. */
    private static void writeMavenPom(Path path, String artifactId) throws Exception {
        writeMavenPom(path, artifactId, null);
    }

    /** Writes a minimal Maven pom.xml with an optional explicit Java release version. */
    private static void writeMavenPom(Path path, String artifactId, @Nullable String javaVersion)
            throws Exception {
        // NOTE(java-port): the Kotlin trimMargin() block, already evaluated; it is interpolated
        // into
        // the raw string before trimIndent(), exactly as the Kotlin template did.
        String versionBlock =
                javaVersion != null
                        ? String.join(
                                "\n",
                                "  <properties>",
                                "    <maven.compiler.release>"
                                        + javaVersion
                                        + "</maven.compiler.release>",
                                "  </properties>")
                        : "";
        Files.writeString(
                path,
                trimIndent(
                        String.join(
                                "\n",
                                "",
                                "                <project>",
                                "                  <modelVersion>4.0.0</modelVersion>",
                                "                  <groupId>com.example</groupId>",
                                "                  <artifactId>" + artifactId + "</artifactId>",
                                "                  <version>1.0</version>" + versionBlock,
                                "                </project>",
                                "                ")));
    }

    /** Writes a Gradle Kotlin DSL build file with a {@code jvmToolchain(N)} declaration. */
    private static void writeGradleKtsToolchain(Path path, int version) throws Exception {
        Files.writeString(
                path,
                String.join(
                        "\n",
                        "plugins { kotlin(\"jvm\") }",
                        "kotlin { jvmToolchain(" + version + ") }"));
    }

    /** Writes a Gradle Groovy DSL build file with {@code sourceCompatibility}. */
    private static void writeGradleGroovySource(Path path, String version) throws Exception {
        Files.writeString(
                path,
                String.join(
                        "\n",
                        "plugins { id 'java' }",
                        "sourceCompatibility = '" + version + "'",
                        "targetCompatibility = '" + version + "'"));
    }

    // ─── Maven multi-module ───────────────────────────────────────────────────

    @Test
    @DisplayName("Maven multi-module each submodule gets its own declared Java version")
    void mavenMultiModuleEachSubmoduleGetsItsOwnDeclaredJavaVersion() throws Exception {
        // Root: Java 11
        writeMavenPom(projectDir.resolve("pom.xml"), "root", "11");

        // module-a: Java 8
        Path modA = Files.createDirectories(projectDir.resolve("module-a"));
        writeMavenPom(modA.resolve("pom.xml"), "module-a", "8");
        Path srcA = Files.createDirectories(modA.resolve("src/main/java"));
        Files.writeString(srcA.resolve("ModuleA.java"), "class ModuleA {}");

        // module-b: Java 17
        Path modB = Files.createDirectories(projectDir.resolve("module-b"));
        writeMavenPom(modB.resolve("pom.xml"), "module-b", "17");
        Path srcB = Files.createDirectories(modB.resolve("src/main/java"));
        Files.writeString(srcB.resolve("ModuleB.java"), "class ModuleB {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        JavaVersion vA = versions.get("ModuleA.java");
        assertNotNull(vA, "ModuleA.java must be present");
        assertEquals(
                "8",
                vA.getSourceCompatibility(),
                "module-a declares Java 8; ModuleA.java must receive marker '8'");

        JavaVersion vB = versions.get("ModuleB.java");
        assertNotNull(vB, "ModuleB.java must be present");
        assertEquals(
                "17",
                vB.getSourceCompatibility(),
                "module-b declares Java 17; ModuleB.java must receive marker '17'");
    }

    @Test
    @DisplayName("Maven multi-module root-level Java files get root pom version")
    void mavenMultiModuleRootLevelJavaFilesGetRootPomVersion() throws Exception {
        // Root: Java 21
        writeMavenPom(projectDir.resolve("pom.xml"), "root", "21");

        Path rootSrc = Files.createDirectories(projectDir.resolve("src/main/java"));
        Files.writeString(rootSrc.resolve("Root.java"), "class Root {}");

        // Also a submodule with a different version (to confirm root file isn't affected)
        Path modA = Files.createDirectories(projectDir.resolve("module-a"));
        writeMavenPom(modA.resolve("pom.xml"), "module-a", "11");
        Files.writeString(
                Files.createDirectories(modA.resolve("src/main/java")).resolve("ModuleA.java"),
                "class ModuleA {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals(
                "21",
                sourceCompatibility(versions.get("Root.java")),
                "Root.java is under the root pom and must get version 21");
        assertEquals(
                "11",
                sourceCompatibility(versions.get("ModuleA.java")),
                "ModuleA.java is under module-a pom and must get version 11");
    }

    @Test
    @DisplayName("Maven multi-module submodule with no explicit version inherits root version")
    void mavenMultiModuleSubmoduleWithNoExplicitVersionInheritsRootVersion() throws Exception {
        // Root declares Java 17
        writeMavenPom(projectDir.resolve("pom.xml"), "root", "17");

        // module-a has a pom.xml but no Java version configured
        Path modA = Files.createDirectories(projectDir.resolve("module-a"));
        writeMavenPom(modA.resolve("pom.xml"), "module-a", null);
        Files.writeString(
                Files.createDirectories(modA.resolve("src/main/java")).resolve("ModuleA.java"),
                "class ModuleA {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals(
                "17",
                sourceCompatibility(versions.get("ModuleA.java")),
                "module-a has no explicit Java version; must inherit root's Java 17 by walking up");
    }

    @Test
    @DisplayName(
            "Maven multi-module three level nesting uses nearest ancestor with explicit version")
    void mavenMultiModuleThreeLevelNestingUsesNearestAncestorWithExplicitVersion()
            throws Exception {
        // Root: Java 11
        writeMavenPom(projectDir.resolve("pom.xml"), "root", "11");

        // parent-module: no explicit Java version
        Path parentMod = Files.createDirectories(projectDir.resolve("parent-module"));
        writeMavenPom(parentMod.resolve("pom.xml"), "parent-module", null);

        // child-module (nested under parent-module): Java 17
        Path childMod = Files.createDirectories(parentMod.resolve("child-module"));
        writeMavenPom(childMod.resolve("pom.xml"), "child-module", "17");
        Files.writeString(
                Files.createDirectories(childMod.resolve("src/main/java")).resolve("Child.java"),
                "class Child {}");

        // sibling: no explicit version — should inherit root (Java 11)
        Path siblingMod = Files.createDirectories(projectDir.resolve("sibling-module"));
        writeMavenPom(siblingMod.resolve("pom.xml"), "sibling-module", null);
        Files.writeString(
                Files.createDirectories(siblingMod.resolve("src/main/java"))
                        .resolve("Sibling.java"),
                "class Sibling {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals(
                "17",
                sourceCompatibility(versions.get("Child.java")),
                "child-module declares Java 17 explicitly; must win over parent-module "
                        + "(no version) and root (Java 11)");
        assertEquals(
                "11",
                sourceCompatibility(versions.get("Sibling.java")),
                "sibling-module has no explicit version; walks up through empty parent pom to"
                        + " root's Java 11");
    }

    @Test
    @DisplayName("Maven multi-module all three submodules get independent versions")
    void mavenMultiModuleAllThreeSubmodulesGetIndependentVersions() throws Exception {
        writeMavenPom(projectDir.resolve("pom.xml"), "root", "21");

        for (VersionedModule module :
                List.of(
                        new VersionedModule("8", "alpha"),
                        new VersionedModule("11", "beta"),
                        new VersionedModule("17", "gamma"))) {
            String ver = module.version();
            String name = module.name();
            Path mod = Files.createDirectories(projectDir.resolve(name));
            writeMavenPom(mod.resolve("pom.xml"), name, ver);
            Files.writeString(
                    Files.createDirectories(mod.resolve("src/main/java"))
                            .resolve(capitalize(name) + ".java"),
                    "class " + capitalize(name) + " {}");
        }

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals("8", sourceCompatibility(versions.get("Alpha.java")));
        assertEquals("11", sourceCompatibility(versions.get("Beta.java")));
        assertEquals("17", sourceCompatibility(versions.get("Gamma.java")));
    }

    // ─── Gradle multi-module ─────────────────────────────────────────────────

    @Test
    @DisplayName("Gradle multi-module each subproject gets its own declared Java version")
    void gradleMultiModuleEachSubprojectGetsItsOwnDeclaredJavaVersion() throws Exception {
        // Root: Java 21 via toolchain
        writeGradleKtsToolchain(projectDir.resolve("build.gradle.kts"), 21);
        Files.writeString(
                projectDir.resolve("settings.gradle.kts"), "include(\"module-a\", \"module-b\")");

        // module-a: Java 11 via sourceCompatibility
        Path modA = Files.createDirectories(projectDir.resolve("module-a"));
        writeGradleGroovySource(modA.resolve("build.gradle"), "11");
        Files.writeString(
                Files.createDirectories(modA.resolve("src/main/java")).resolve("ModuleA.java"),
                "class ModuleA {}");

        // module-b: Java 17 via toolchain
        Path modB = Files.createDirectories(projectDir.resolve("module-b"));
        writeGradleKtsToolchain(modB.resolve("build.gradle.kts"), 17);
        Files.writeString(
                Files.createDirectories(modB.resolve("src/main/java")).resolve("ModuleB.java"),
                "class ModuleB {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals(
                "11",
                sourceCompatibility(versions.get("ModuleA.java")),
                "module-a declares Java 11; ModuleA.java must receive marker '11'");
        assertEquals(
                "17",
                sourceCompatibility(versions.get("ModuleB.java")),
                "module-b declares Java 17; ModuleB.java must receive marker '17'");
    }

    @Test
    @DisplayName("Gradle multi-module subproject without build file walks up to root")
    void gradleMultiModuleSubprojectWithoutBuildFileWalksUpToRoot() throws Exception {
        // Root declares Java 21
        writeGradleKtsToolchain(projectDir.resolve("build.gradle.kts"), 21);

        // module-a has NO build file at all
        Path modA = Files.createDirectories(projectDir.resolve("module-a"));
        Files.writeString(
                Files.createDirectories(modA.resolve("src/main/java")).resolve("ModuleA.java"),
                "class ModuleA {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals(
                "21",
                sourceCompatibility(versions.get("ModuleA.java")),
                "module-a has no build file; must walk up to root build.gradle.kts (Java 21)");
    }

    @Test
    @DisplayName("Gradle multi-module files in root src get root build file version")
    void gradleMultiModuleFilesInRootSrcGetRootBuildFileVersion() throws Exception {
        writeGradleKtsToolchain(projectDir.resolve("build.gradle.kts"), 17);

        Path rootSrc = Files.createDirectories(projectDir.resolve("src/main/java"));
        Files.writeString(rootSrc.resolve("RootApp.java"), "class RootApp {}");

        // Submodule with different version
        Path modA = Files.createDirectories(projectDir.resolve("module-a"));
        writeGradleGroovySource(modA.resolve("build.gradle"), "11");
        Files.writeString(
                Files.createDirectories(modA.resolve("src/main/java")).resolve("ModuleA.java"),
                "class ModuleA {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals(
                "17",
                sourceCompatibility(versions.get("RootApp.java")),
                "RootApp.java is in root src; must get root build.gradle.kts version (Java 17)");
        assertEquals("11", sourceCompatibility(versions.get("ModuleA.java")));
    }

    @Test
    @DisplayName("Gradle multi-module mixed DSL subprojects each get correct version")
    void gradleMultiModuleMixedDSLSubprojectsEachGetCorrectVersion() throws Exception {
        writeGradleKtsToolchain(projectDir.resolve("build.gradle.kts"), 21);

        // module-a: Groovy DSL
        Path modA = Files.createDirectories(projectDir.resolve("module-a"));
        writeGradleGroovySource(modA.resolve("build.gradle"), "8");
        Files.writeString(
                Files.createDirectories(modA.resolve("src/main/java")).resolve("Alpha.java"),
                "class Alpha {}");

        // module-b: Kotlin DSL toolchain
        Path modB = Files.createDirectories(projectDir.resolve("module-b"));
        writeGradleKtsToolchain(modB.resolve("build.gradle.kts"), 11);
        Files.writeString(
                Files.createDirectories(modB.resolve("src/main/java")).resolve("Beta.java"),
                "class Beta {}");

        // module-c: no build file — inherits root (21)
        Path modC = Files.createDirectories(projectDir.resolve("module-c"));
        Files.writeString(
                Files.createDirectories(modC.resolve("src/main/java")).resolve("Gamma.java"),
                "class Gamma {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals("8", sourceCompatibility(versions.get("Alpha.java")));
        assertEquals("11", sourceCompatibility(versions.get("Beta.java")));
        assertEquals("21", sourceCompatibility(versions.get("Gamma.java")));
    }

    // ─── Backward compatibility ───────────────────────────────────────────────

    @Test
    @DisplayName("single-module Maven project behavior is unchanged")
    void singleModuleMavenProjectBehaviorIsUnchanged() throws Exception {
        writeMavenPom(projectDir.resolve("pom.xml"), "single", "17");
        Path srcDir = Files.createDirectories(projectDir.resolve("src/main/java"));
        Files.writeString(srcDir.resolve("App.java"), "class App {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals(
                "17",
                sourceCompatibility(versions.get("App.java")),
                "Single-module project must still detect version correctly from root pom.xml");
    }

    @Test
    @DisplayName("single-module Gradle project behavior is unchanged")
    void singleModuleGradleProjectBehaviorIsUnchanged() throws Exception {
        writeGradleKtsToolchain(projectDir.resolve("build.gradle.kts"), 21);
        Path srcDir = Files.createDirectories(projectDir.resolve("src/main/java"));
        Files.writeString(srcDir.resolve("App.java"), "class App {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        assertEquals(
                "21",
                sourceCompatibility(versions.get("App.java")),
                "Single-module Gradle project must still detect version correctly");
    }

    @Test
    @DisplayName("no build file at all falls back to JVM version for all files")
    void noBuildFileAtAllFallsBackToJVMVersionForAllFiles() throws Exception {
        // No pom.xml or build.gradle anywhere
        Path srcDir = Files.createDirectories(projectDir.resolve("src/main/java"));
        Files.writeString(srcDir.resolve("App.java"), "class App {}");

        Map<String, JavaVersion> versions = buildAndGetVersionsPerFile();

        String property = System.getProperty("java.version");
        String v = property != null ? property : "";
        String stripped = v.startsWith("1.") ? v.substring("1.".length()) : v;
        int dot = stripped.indexOf('.');
        String jvmMajor = dot < 0 ? stripped : stripped.substring(0, dot);
        assertEquals(
                jvmMajor,
                sourceCompatibility(versions.get("App.java")),
                "No build file → must fall back to running JVM version");
    }

    /** Kotlin's {@code Pair<String, String>} of a Java version and a module name. */
    private record VersionedModule(String version, String name) {}

    /** Kotlin's {@code versions[name]?.sourceCompatibility}. */
    private static @Nullable String sourceCompatibility(@Nullable JavaVersion version) {
        return version == null ? null : version.getSourceCompatibility();
    }

    /** Kotlin's {@code replaceFirstChar { it.uppercaseChar() }}. */
    private static String capitalize(String name) {
        return name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * Kotlin's {@code String.trimIndent()}: drops a blank first/last line, removes the common
     * leading whitespace of the non-blank lines and keeps every other character.
     */
    private static String trimIndent(String text) {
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

    /** Kotlin's {@code File.deleteRecursively()}: best effort, never throws. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try {
            Files.walkFileTree(
                    root,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                            try {
                                Files.delete(file);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFileFailed(Path file, IOException exc) {
                            ok[0] = false;
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult postVisitDirectory(
                                Path dir, @Nullable IOException exc) {
                            try {
                                Files.delete(dir);
                            } catch (IOException e) {
                                ok[0] = false;
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            return false;
        }
        return ok[0];
    }
}
