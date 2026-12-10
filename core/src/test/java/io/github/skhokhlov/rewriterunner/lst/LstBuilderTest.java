package io.github.skhokhlov.rewriterunner.lst;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.NoOpRunnerLogger;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.config.ParseConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.openrewrite.ExecutionContext;
import org.openrewrite.ParseExceptionResult;
import org.openrewrite.Parser;
import org.openrewrite.SourceFile;
import org.openrewrite.gradle.GradleParser;
import org.openrewrite.java.internal.JavaTypeCache;
import org.openrewrite.java.tree.J;
import org.openrewrite.java.tree.JavaType;
import org.openrewrite.marker.Markers;
import org.openrewrite.marker.OperatingSystemProvenance;
import org.openrewrite.maven.MavenParser;
import org.openrewrite.maven.tree.MavenResolutionResult;
import org.openrewrite.text.PlainText;
import org.openrewrite.tree.ParseError;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Integration tests for {@link LstBuilder#build}: parser routing, 3-stage classpath pipeline,
 * compile-on-demand, and Gradle DSL classpath resolution.
 *
 * <p>Extension filtering and file collection logic is covered by {@link
 * io.github.skhokhlov.rewriterunner.lst.utils.FileCollectorTest}.
 */
class LstBuilderTest {
    private Path projectDir = Path.of("");

    @BeforeEach
    void setUp() throws Exception {
        projectDir = Files.createTempDirectory("lstb-");
    }

    @AfterEach
    void tearDown() {
        deleteRecursively(projectDir);
    }

    private final ToolConfig toolConfig = new ToolConfig(NoOpRunnerLogger.INSTANCE);

    /** A ProjectBuildStage that always returns null (simulates broken build tool). */
    private final ProjectBuildStage failingBuildTool =
            new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                @Override
                public @Nullable List<Path> extractClasspath(Path projectDir) {
                    return null;
                }
            };

    private LstBuilder lstBuilder() {
        return lstBuilder(failingBuildTool, NoOpRunnerLogger.INSTANCE, null);
    }

    private LstBuilder lstBuilder(ProjectBuildStage buildTool) {
        return lstBuilder(buildTool, NoOpRunnerLogger.INSTANCE, null);
    }

    private LstBuilder lstBuilder(RunnerLogger logger) {
        return lstBuilder(failingBuildTool, logger, null);
    }

    private LstBuilder lstBuilder(ProjectBuildStage buildTool, RunnerLogger logger) {
        return lstBuilder(buildTool, logger, null);
    }

    // NOTE(java-port): a null factory stands in for the Kotlin default argument, which creates
    // Stage 4 with an isolated user home under the temporary project directory.
    private LstBuilder lstBuilder(
            ProjectBuildStage buildTool,
            RunnerLogger logger,
            @Nullable Function<Path, LocalRepositoryStage> localRepositoryStageFactory) {
        Function<Path, LocalRepositoryStage> factory =
                localRepositoryStageFactory != null
                        ? localRepositoryStageFactory
                        : dir ->
                                new LocalRepositoryStage(
                                        dir, logger, projectDir.resolve("isolated-home"));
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
        BuildFileParseStage noOpBuildFileStage =
                new BuildFileParseStage(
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
                logger,
                projectDir.resolve("cache"),
                toolConfig,
                buildTool,
                noOpDepStage,
                noOpBuildFileStage,
                factory);
    }

    private static void seedDependencyJar(Path jar) throws Exception {
        Path fixtureDir = Files.createTempDirectory("stage4-dependency-");
        try {
            Path source = fixtureDir.resolve("CachedType.java");
            Files.writeString(source, "package fixture; public class CachedType {}");
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            assertNotNull(compiler);
            assertEquals(
                    0,
                    compiler.run(null, null, null, "-d", fixtureDir.toString(), source.toString()));
            try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
                output.putNextEntry(new JarEntry("fixture/CachedType.class"));
                Files.copy(fixtureDir.resolve("fixture/CachedType.class"), output);
                output.closeEntry();
            }
        } finally {
            deleteRecursively(fixtureDir);
        }
    }

    private static void assertCachedTypeResolved(LstBuildResult result) {
        J.CompilationUnit source = (J.CompilationUnit) single(result.sourceFiles());
        J.VariableDeclarations field =
                (J.VariableDeclarations)
                        single(single(source.getClasses()).getBody().getStatements());
        assertEquals(
                "fixture.CachedType",
                ((JavaType.FullyQualified) field.getType()).getFullyQualifiedName());
    }

    @Test
    @DisplayName("does not create Stage 4 when an earlier stage resolves the classpath")
    void doesNotCreateStage4WhenAnEarlierStageResolvesTheClasspath() throws Exception {
        Path jar = projectDir.resolve("cached.jar");
        seedDependencyJar(jar);
        ProjectBuildStage buildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public List<Path> extractClasspath(Path projectDir) {
                        return List.of(jar);
                    }
                };
        Files.writeString(
                projectDir.resolve("Hello.java"), "class Hello { fixture.CachedType value; }");
        LstBuildResult result =
                lstBuilder(
                                buildTool,
                                NoOpRunnerLogger.INSTANCE,
                                dir -> {
                                    throw new IllegalStateException(
                                            "Stage 4 should not be created");
                                })
                        .build(projectDir);
        assertEquals(UsedExecutionStage.BUILD_TOOL, result.executionDiagnostics().stageUsed());
        assertCachedTypeResolved(result);
    }

    // ─── Path-glob exclusion (integration smoke tests) ────────────────────────
    // Full unit tests for FileCollector.collectFiles live in FileCollectorTest.

    @Test
    @DisplayName("excludePaths skips files matching the glob")
    void excludePathsSkipsFilesMatchingTheGlob() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Files.createDirectories(projectDir.resolve("docs"));
        Files.writeString(projectDir.resolve("docs/notes.md"), "# notes");

        List<SourceFile> sources = lstBuilder().build(projectDir, List.of("**/*.md")).sourceFiles();

        List<String> paths = pathsOf(sources);
        assertTrue(paths.stream().anyMatch(it -> it.endsWith(".java")), "Java file should remain");
        assertTrue(
                paths.stream().noneMatch(it -> it.endsWith(".md")),
                "Markdown file should be excluded");
    }

    @Test
    @DisplayName("plain text mask matched files parse as PlainText with provenance markers")
    void plainTextMaskMatchedFilesParseAsPlainTextWithProvenanceMarkers() throws Exception {
        Files.writeString(projectDir.resolve("CODEOWNERS"), "* @team");

        LstBuildResult result =
                lstBuilder()
                        .build(
                                projectDir,
                                toolConfig.parse().excludePaths(),
                                List.of("**/CODEOWNERS"));

        SourceFile source = single(result.sourceFiles());
        assertEquals("CODEOWNERS", source.getSourcePath().toString());
        assertTrue(source instanceof PlainText, "CODEOWNERS should parse as PlainText");
        assertTrue(
                source.getMarkers().findFirst(OperatingSystemProvenance.class).isPresent(),
                "Provenance markers should be attached to plain-text files");
        assertEquals(1, result.executionDiagnostics().parsedFileCount());
    }

    @Test
    @DisplayName("empty plainTextMasks falls back to upstream defaults")
    void emptyPlainTextMasksFallsBackToUpstreamDefaults() throws Exception {
        Files.writeString(projectDir.resolve("CODEOWNERS"), "* @team");

        List<SourceFile> sources =
                lstBuilder()
                        .build(projectDir, toolConfig.parse().excludePaths(), List.of())
                        .sourceFiles();

        assertEquals(List.of("CODEOWNERS"), pathsOf(sources));
        assertTrue(single(sources) instanceof PlainText);
    }

    @Test
    @DisplayName("custom plainTextMasks replace upstream defaults")
    void customPlainTextMasksReplaceUpstreamDefaults() throws Exception {
        Files.writeString(projectDir.resolve("CODEOWNERS"), "* @team");
        Files.writeString(projectDir.resolve("OWNERS"), "* @custom");

        List<SourceFile> sources =
                lstBuilder()
                        .build(projectDir, toolConfig.parse().excludePaths(), List.of("**/OWNERS"))
                        .sourceFiles();

        assertEquals(List.of("OWNERS"), pathsOf(sources));
    }

    @Test
    @DisplayName("tool config plainTextMasks are used when build override is empty")
    void toolConfigPlainTextMasksAreUsedWhenBuildOverrideIsEmpty() throws Exception {
        Files.writeString(projectDir.resolve("CODEOWNERS"), "* @team");
        Files.writeString(projectDir.resolve("OWNERS"), "* @custom");
        ToolConfig config =
                new ToolConfig(NoOpRunnerLogger.INSTANCE)
                        .withParse(new ParseConfig(List.of(), List.of("**/OWNERS")));
        LstBuilder builder =
                new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        config,
                        failingBuildTool,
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
                        },
                        new BuildFileParseStage(
                                AetherContext.build(
                                        projectDir.resolve("cache").resolve("repository"),
                                        NoOpRunnerLogger.INSTANCE),
                                NoOpRunnerLogger.INSTANCE) {
                            @Override
                            public @Nullable ClasspathResolutionResult resolve(
                                    Path projectDir, List<ParseFailure> parseFailures) {
                                return null;
                            }
                        });

        List<SourceFile> sources = builder.build(projectDir).sourceFiles();

        assertEquals(List.of("OWNERS"), pathsOf(sources));
    }

    @Test
    @DisplayName("default plainTextMasks includes representative upstream masks")
    void defaultPlainTextMasksIncludesRepresentativeUpstreamMasks() {
        assertTrue(ToolConfigDefaults.DEFAULT_PLAIN_TEXT_MASKS.contains("**/CODEOWNERS"));
        assertTrue(ToolConfigDefaults.DEFAULT_PLAIN_TEXT_MASKS.contains("**/*.md"));
        assertTrue(ToolConfigDefaults.DEFAULT_PLAIN_TEXT_MASKS.contains("**/[mM]akefile"));
        assertTrue(ToolConfigDefaults.DEFAULT_PLAIN_TEXT_MASKS.contains("**/*.css"));
        assertTrue(ToolConfigDefaults.DEFAULT_PLAIN_TEXT_MASKS.contains("**/Dockerfile*"));
    }

    // ─── Multi-language parsing ───────────────────────────────────────────────

    @Test
    @DisplayName("all supported file types are parsed by default")
    void allSupportedFileTypesAreParsedByDefault() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Files.writeString(projectDir.resolve("Main.kt"), "fun main() {}");
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// gradle script");
        Files.writeString(projectDir.resolve("build.gradle"), "// gradle script");
        Files.writeString(projectDir.resolve("Helper.groovy"), "class Helper {}");
        Files.writeString(projectDir.resolve("config.yaml"), "key: value");
        Files.writeString(projectDir.resolve("data.json"), "{}");
        Files.writeString(projectDir.resolve("pom.xml"), "<project/>");
        Files.writeString(projectDir.resolve("app.properties"), "key=value");
        Files.writeString(projectDir.resolve("config.toml"), "[package]\nname = \"example\"");
        Files.writeString(
                projectDir.resolve("main.tf"), "provider \"aws\" {\n  region = \"us-east-1\"\n}");
        Files.writeString(
                projectDir.resolve("hello.proto"), "syntax = \"proto3\";\npackage example;");
        Files.writeString(projectDir.resolve("Dockerfile"), "FROM ubuntu:22.04");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();

        List<String> paths = pathsOf(sources);
        assertTrue(paths.stream().anyMatch(it -> it.endsWith(".java")), "Java should be parsed");
        assertTrue(paths.stream().anyMatch(it -> it.endsWith(".kt")), "Kotlin should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.endsWith(".gradle.kts")),
                "Gradle Kotlin DSL should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.endsWith(".gradle")),
                "Gradle Groovy DSL should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.endsWith(".groovy")), "Groovy should be parsed");
        assertTrue(paths.stream().anyMatch(it -> it.endsWith(".yaml")), "YAML should be parsed");
        assertTrue(paths.stream().anyMatch(it -> it.endsWith(".json")), "JSON should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.endsWith(".xml")),
                "XML (pom.xml via MavenParser) should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.endsWith(".properties")),
                "Properties should be parsed");
        assertTrue(paths.stream().anyMatch(it -> it.endsWith(".toml")), "TOML should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.endsWith(".tf")),
                "Terraform (.tf) should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.endsWith(".proto")), "Protobuf should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.equals("Dockerfile")),
                "Dockerfile should be parsed by name");
    }

    @Test
    @DisplayName("restricted specialized build parses only owned files and skips classpath stages")
    void restrictedSpecializedBuildParsesOnlyOwnedFilesAndSkipsClasspathStages() throws Exception {
        Files.createDirectories(projectDir.resolve("src/main/java"));
        Files.writeString(projectDir.resolve("src/main/java/App.java"), "class App {}");
        Files.writeString(projectDir.resolve("config.yaml"), "key: value");
        Files.writeString(projectDir.resolve("README.md"), "# docs");
        Files.writeString(projectDir.resolve("main.tf"), "resource \"local_file\" \"x\" {}");
        Files.writeString(
                projectDir.resolve("hello.proto"), "syntax = \"proto3\";\nmessage Hello {}");
        Files.writeString(projectDir.resolve("Dockerfile"), "FROM ubuntu:22.04");

        AtomicInteger classpathCalls = new AtomicInteger();
        ProjectBuildStage trackingBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable List<Path> extractClasspath(Path projectDir) {
                        classpathCalls.incrementAndGet();
                        return null;
                    }
                };

        LstBuildResult result =
                lstBuilder(trackingBuildTool).build(projectDir, SpecializedOwnership.EXTENSIONS);

        Set<String> paths =
                result.sourceFiles().stream()
                        .map(it -> it.getSourcePath().toString())
                        .collect(Collectors.toSet());
        assertEquals(Set.of("main.tf", "hello.proto", "Dockerfile"), paths);
        assertEquals(0, classpathCalls.get());
        assertNull(result.executionDiagnostics().stageUsed());
        assertEquals(3, result.executionDiagnostics().parsedFileCount());
    }

    @Test
    @DisplayName("gradle.kts files and plain kts files are both parsed under kts extension")
    void gradleKtsFilesAndPlainKtsFilesAreBothParsedUnderKtsExtension() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "// gradle kotlin dsl");
        Files.writeString(projectDir.resolve("settings.gradle.kts"), "// settings");
        Files.writeString(projectDir.resolve("script.kts"), "// plain kts script");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();

        List<String> paths = pathsOf(sources);
        assertEquals(3, sources.size(), "All three .kts files should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.equals("build.gradle.kts")),
                "build.gradle.kts should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.equals("settings.gradle.kts")),
                "settings.gradle.kts should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.equals("script.kts")),
                "plain script.kts should be parsed");
    }

    @Test
    @DisplayName("groovy files and gradle files are both parsed under their respective extensions")
    void groovyFilesAndGradleFilesAreBothParsedUnderTheirRespectiveExtensions() throws Exception {
        Files.writeString(projectDir.resolve("Helper.groovy"), "class Helper {}");
        Files.writeString(projectDir.resolve("build.gradle"), "// gradle groovy dsl");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();

        List<String> paths = pathsOf(sources);
        assertEquals(2, sources.size(), "Both .groovy and .gradle files should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.endsWith(".groovy")),
                "Groovy file should be parsed");
        assertTrue(
                paths.stream().anyMatch(it -> it.endsWith(".gradle")),
                "Gradle file should be parsed");
    }

    @Test
    @DisplayName("yml extension is treated same as yaml")
    void ymlExtensionIsTreatedSameAsYaml() throws Exception {
        Files.writeString(projectDir.resolve("app.yml"), "spring:\n  port: 8080");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size());
    }

    // ─── TOML / HCL / Protobuf / Docker parsers ──────────────────────────────

    @Test
    @DisplayName("toml files are parsed")
    void tomlFilesAreParsed() throws Exception {
        Files.writeString(
                projectDir.resolve("Cargo.toml"),
                "[package]\nname = \"example\"\nversion = \"0.1.0\"\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "TOML file should be parsed");
        assertTrue(first(sources).getSourcePath().toString().endsWith(".toml"));
    }

    @Test
    @DisplayName("hcl files are parsed")
    void hclFilesAreParsed() throws Exception {
        Files.writeString(
                projectDir.resolve("config.hcl"),
                "variable \"region\" {\n  default = \"us-east-1\"\n}\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "HCL file should be parsed");
    }

    @Test
    @DisplayName("tf files are parsed")
    void tfFilesAreParsed() throws Exception {
        Files.writeString(
                projectDir.resolve("main.tf"), "provider \"aws\" {\n  region = \"us-east-1\"\n}\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "Terraform (.tf) file should be parsed");
    }

    @Test
    @DisplayName("tfvars files are parsed")
    void tfvarsFilesAreParsed() throws Exception {
        Files.writeString(projectDir.resolve("terraform.tfvars"), "region = \"us-east-1\"\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "Terraform variable (.tfvars) file should be parsed");
    }

    @Test
    @DisplayName("hcl tf and tfvars are all parsed together under hcl extension group")
    void hclTfAndTfvarsAreAllParsedTogetherUnderHclExtensionGroup() throws Exception {
        Files.writeString(
                projectDir.resolve("config.hcl"), "variable \"env\" {\n  default = \"dev\"\n}\n");
        Files.writeString(
                projectDir.resolve("main.tf"), "provider \"aws\" {\n  region = \"us-east-1\"\n}\n");
        Files.writeString(projectDir.resolve("terraform.tfvars"), "env = \"prod\"\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(3, sources.size(), "All three HCL-family extensions should be parsed");
    }

    @Test
    @DisplayName("proto files are parsed")
    void protoFilesAreParsed() throws Exception {
        Files.writeString(
                projectDir.resolve("hello.proto"),
                "syntax = \"proto3\";\npackage example;\nmessage Hello {\n  string name = 1;\n}\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "Protobuf file should be parsed");
    }

    @Test
    @DisplayName("dockerfile with dockerfile extension is parsed")
    void dockerfileWithDockerfileExtensionIsParsed() throws Exception {
        Files.writeString(
                projectDir.resolve("service.dockerfile"),
                "FROM ubuntu:22.04\nRUN apt-get update\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), ".dockerfile extension should be parsed");
    }

    @Test
    @DisplayName("containerfile with containerfile extension is parsed")
    void containerfileWithContainerfileExtensionIsParsed() throws Exception {
        Files.writeString(
                projectDir.resolve("service.containerfile"),
                "FROM ubuntu:22.04\nRUN dnf install -y bash\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), ".containerfile extension should be parsed");
    }

    @Test
    @DisplayName("Dockerfile without extension is parsed when dockerfile extension is included")
    void dockerfileWithoutExtensionIsParsedWhenDockerfileExtensionIsIncluded() throws Exception {
        Files.writeString(projectDir.resolve("Dockerfile"), "FROM ubuntu:22.04\nRUN echo hello\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "Dockerfile (no extension) should be parsed by name");
        assertEquals("Dockerfile", first(sources).getSourcePath().toString());
    }

    @Test
    @DisplayName("Dockerfile.dev is parsed by name prefix when dockerfile extension is included")
    void dockerfileDevIsParsedByNamePrefixWhenDockerfileExtensionIsIncluded() throws Exception {
        Files.writeString(projectDir.resolve("Dockerfile.dev"), "FROM ubuntu:22.04\nENV ENV=dev\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "Dockerfile.dev should be parsed by name prefix");
    }

    @Test
    @DisplayName(
            "Containerfile without extension is parsed by name when dockerfile extension included")
    void containerfileWithoutExtensionIsParsedByNameWhenDockerfileExtensionIncluded()
            throws Exception {
        Files.writeString(
                projectDir.resolve("Containerfile"), "FROM fedora:latest\nRUN dnf -y update\n");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "Containerfile (no extension) should be parsed by name");
    }

    // ─── Maven POM parser ─────────────────────────────────────────────────────

    @Test
    @DisplayName("pom.xml is parsed with MavenParser and has MavenResolutionResult marker")
    void pomXmlIsParsedWithMavenParserAndHasMavenResolutionResultMarker() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>my-app</artifactId>
                  <version>1.0.0</version>
                </project>\
                """);

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "pom.xml should be parsed");
        SourceFile pom = first(sources);
        assertEquals("pom.xml", pom.getSourcePath().toString());
        assertTrue(
                pom.getMarkers().findFirst(MavenResolutionResult.class).isPresent(),
                "pom.xml should have MavenResolutionResult marker from MavenParser");
    }

    @Test
    @DisplayName("non-pom xml files do NOT have MavenResolutionResult marker")
    void nonPomXmlFilesDoNOTHaveMavenResolutionResultMarker() throws Exception {
        Files.writeString(
                projectDir.resolve("config.xml"),
                "<configuration><key>value</key></configuration>");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(1, sources.size(), "config.xml should be parsed");
        assertFalse(
                first(sources).getMarkers().findFirst(MavenResolutionResult.class).isPresent(),
                "Generic XML file should NOT have MavenResolutionResult marker");
    }

    @Test
    @DisplayName("pom.xml and other xml files are both parsed when xml extension is included")
    void pomXmlAndOtherXmlFilesAreBothParsedWhenXmlExtensionIsIncluded() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion>"
                        + "<groupId>com.example</groupId>"
                        + "<artifactId>app</artifactId>"
                        + "<version>1.0</version></project>");
        Files.writeString(projectDir.resolve("config.xml"), "<config/>");
        Files.writeString(projectDir.resolve("logback.xml"), "<configuration/>");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();
        assertEquals(3, sources.size(), "All 3 xml files should be parsed");
        List<String> paths = pathsOf(sources);
        assertTrue(paths.contains("pom.xml"));
        assertTrue(paths.contains("config.xml"));
        assertTrue(paths.contains("logback.xml"));
        SourceFile pom = first(sources, it -> it.getSourcePath().toString().equals("pom.xml"));
        assertTrue(
                pom.getMarkers().findFirst(MavenResolutionResult.class).isPresent(),
                "pom.xml should have Maven marker");
        SourceFile config =
                first(sources, it -> it.getSourcePath().toString().equals("config.xml"));
        assertFalse(
                config.getMarkers().findFirst(MavenResolutionResult.class).isPresent(),
                "config.xml should NOT have Maven marker");
    }

    @Test
    @DisplayName("pom.xml is NOT parsed when excluded via excludePaths glob")
    void pomXmlIsNOTParsedWhenExcludedViaExcludePathsGlob() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                "<project><modelVersion>4.0.0</modelVersion>"
                        + "<groupId>com.example</groupId>"
                        + "<artifactId>app</artifactId>"
                        + "<version>1.0</version></project>");
        Files.writeString(projectDir.resolve("app.properties"), "key=value");

        List<SourceFile> sources = lstBuilder().build(projectDir, List.of("pom.xml")).sourceFiles();
        assertTrue(
                sources.stream().noneMatch(it -> it.getSourcePath().toString().equals("pom.xml")),
                "pom.xml should be excluded when matched by excludePaths");
    }

    // ─── MavenParser URI failure fallback ────────────────────────────────────

    /**
     * Builds an {@link LstBuilder} whose {@link LstBuilder#buildMavenParser} returns a {@link
     * MavenParser} that throws {@link IllegalArgumentException} (with a {@link
     * java.net.URISyntaxException} cause) for any pom whose relative path matches {@code throwFor}.
     * Mirrors the {@code MavenPomDownloader} failure mode where {@code URI.create(...)} rejects an
     * illegal artifact path.
     */
    private LstBuilder lstBuilderWithMavenStub(Set<String> throwFor) {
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
        BuildFileParseStage noOpBuildFileStage =
                new BuildFileParseStage(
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
                toolConfig,
                failingBuildTool,
                noOpDepStage,
                noOpBuildFileStage) {
            @Override
            protected MavenParser buildMavenParser() {
                return new MavenParser(List.of(), Map.of(), false) {
                    @Override
                    public Stream<SourceFile> parseInputs(
                            Iterable<Parser.Input> sources,
                            @Nullable Path relativeTo,
                            ExecutionContext ctx) {
                        Path cwd = relativeTo != null ? relativeTo : LstBuilderTest.this.projectDir;
                        sources.forEach(input -> {
                            String rel = cwd.relativize(input.getPath()).normalize().toString();
                            if (throwFor.contains(rel)) {
                                throw new IllegalArgumentException(
                                        "Illegal character in path at index 7: " + rel,
                                        new URISyntaxException("bad", "Illegal character"));
                            }
                        });
                        return super.parseInputs(sources, relativeTo, ctx);
                    }
                };
            }
        };
    }

    @Test
    @DisplayName("pom.xml with URI-failure does not abort the build")
    void pomXmlWithURIFailureDoesNotAbortTheBuild() throws Exception {
        // Good pom in a subdirectory so per-file fallback can still resolve it.
        Path module = projectDir.resolve("module");
        Files.createDirectories(module);
        Files.writeString(
                module.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>good</artifactId>
                  <version>1.0.0</version>
                </project>\
                """);
        // Bad pom — content itself is valid XML; the stub MavenParser throws on it.
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>bad</artifactId>
                  <version>1.0.0</version>
                </project>\
                """);

        LstBuildResult result = lstBuilderWithMavenStub(Set.of("pom.xml")).build(projectDir);

        List<SourceFile> poms =
                result.sourceFiles().stream()
                        .filter(it -> it.getSourcePath().getFileName().toString().equals("pom.xml"))
                        .toList();
        assertEquals(2, poms.size(), "Both pom.xml files should be in the LST");

        SourceFile badPom = first(poms, it -> it.getSourcePath().toString().equals("pom.xml"));
        assertFalse(
                badPom.getMarkers().findFirst(MavenResolutionResult.class).isPresent(),
                "Bad pom should be downgraded to XmlParser (no MavenResolutionResult marker)");

        SourceFile goodPom =
                first(
                        poms,
                        it ->
                                it.getSourcePath().toString().endsWith("module/pom.xml")
                                        || it.getSourcePath()
                                                .toString()
                                                .endsWith("module" + File.separator + "pom.xml"));
        assertTrue(
                goodPom.getMarkers().findFirst(MavenResolutionResult.class).isPresent(),
                "Good pom should still be parsed by MavenParser");

        assertEquals(
                1,
                result.executionDiagnostics().parseFailures().size(),
                "Exactly one parse failure should be recorded");
        ParseFailure failure = first(result.executionDiagnostics().parseFailures());
        assertEquals("pom.xml", failure.path());
        assertEquals("MavenParser", failure.parser());
        assertTrue(failure.reason().contains("Illegal character"));
    }

    @Test
    @DisplayName("non-URI MavenParser exceptions still bubble up")
    void nonURIMavenParserExceptionsStillBubbleUp() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>app</artifactId>
                  <version>1.0.0</version>
                </project>\
                """);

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
        BuildFileParseStage noOpBuildFileStage =
                new BuildFileParseStage(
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
        LstBuilder builder =
                new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        failingBuildTool,
                        noOpDepStage,
                        noOpBuildFileStage) {
                    @Override
                    protected MavenParser buildMavenParser() {
                        return new MavenParser(List.of(), Map.of(), false) {
                            @Override
                            public Stream<SourceFile> parseInputs(
                                    Iterable<Parser.Input> sources,
                                    @Nullable Path relativeTo,
                                    ExecutionContext ctx) {
                                throw new IllegalStateException("unrelated bug");
                            }
                        };
                    }
                };

        Throwable thrown = runCatching(() -> builder.build(projectDir));
        assertNotNull(thrown, "An unrelated MavenParser bug must not be swallowed");
        assertTrue(
                thrown instanceof IllegalStateException
                        && "unrelated bug".equals(thrown.getMessage()),
                "Expected the original IllegalStateException to bubble up, got: " + thrown);
    }

    @Test
    @DisplayName("IllegalArgumentException without URISyntaxException cause bubbles up")
    void illegalArgumentExceptionWithoutURISyntaxExceptionCauseBubblesUp() throws Exception {
        // Regression guard: an IllegalArgumentException whose cause chain does NOT
        // include a URISyntaxException must not trigger the XmlParser fallback.
        // Otherwise unrelated MavenParser bugs would be silently downgraded.
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>app</artifactId>
                  <version>1.0.0</version>
                </project>\
                """);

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
        BuildFileParseStage noOpBuildFileStage =
                new BuildFileParseStage(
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
        LstBuilder builder =
                new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        failingBuildTool,
                        noOpDepStage,
                        noOpBuildFileStage) {
                    @Override
                    protected MavenParser buildMavenParser() {
                        return new MavenParser(List.of(), Map.of(), false) {
                            @Override
                            public Stream<SourceFile> parseInputs(
                                    Iterable<Parser.Input> sources,
                                    @Nullable Path relativeTo,
                                    ExecutionContext ctx) {
                                throw new IllegalArgumentException("non-URI validation failure");
                            }
                        };
                    }
                };

        Throwable thrown = runCatching(() -> builder.build(projectDir));
        assertNotNull(thrown, "Non-URI IllegalArgumentException must not be swallowed");
        assertTrue(
                thrown instanceof IllegalArgumentException
                        && "non-URI validation failure".equals(thrown.getMessage()),
                "Expected the original IllegalArgumentException to bubble up, got: " + thrown);
    }

    // ─── 4-stage pipeline fallthrough ────────────────────────────────────────

    @Test
    @DisplayName("stage 1 is attempted first")
    void stage1IsAttemptedFirst() throws Exception {
        AtomicBoolean stage1Called = new AtomicBoolean(false);
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        ProjectBuildStage trackingBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable List<Path> extractClasspath(Path projectDir) {
                        stage1Called.set(true);
                        return null;
                    }
                };
        lstBuilder(trackingBuildTool).build(projectDir);
        assertTrue(stage1Called.get(), "Stage 1 (build tool) should always be attempted first");
    }

    @Test
    @DisplayName("stage 1 result is used when it returns a non-null list")
    void stage1ResultIsUsedWhenItReturnsANonNullList() throws Exception {
        AtomicBoolean stage2Called = new AtomicBoolean(false);
        Path fakeJar = projectDir.resolve("fake.jar");
        Files.writeString(fakeJar, "");

        ProjectBuildStage successfulBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public List<Path> extractClasspath(Path projectDir) {
                        return List.of(fakeJar);
                    }
                };
        DependencyResolutionStage trackingDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        stage2Called.set(true);
                        return null;
                    }
                };

        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        successfulBuildTool,
                        trackingDepStage)
                .build(projectDir);

        assertTrue(!stage2Called.get(), "Stage 2 should NOT be called when Stage 1 succeeds");
    }

    @Test
    @DisplayName("stage 2 is attempted when stage 1 returns null")
    void stage2IsAttemptedWhenStage1ReturnsNull() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        AtomicBoolean stage2Called = new AtomicBoolean(false);
        DependencyResolutionStage trackingDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        stage2Called.set(true);
                        return null;
                    }
                };

        new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        failingBuildTool,
                        trackingDepStage)
                .build(projectDir);

        assertTrue(stage2Called.get(), "Stage 2 should be attempted when Stage 1 fails");
    }

    @Test
    @DisplayName("stage 3 is attempted when stage 1 and stage 2 fail")
    void stage3IsAttemptedWhenStage1AndStage2Fail() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        AtomicBoolean stage3Called = new AtomicBoolean(false);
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
        BuildFileParseStage trackingBuildFileStage =
                new BuildFileParseStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        stage3Called.set(true);
                        return null;
                    }
                };

        new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        failingBuildTool,
                        noOpDepStage,
                        trackingBuildFileStage)
                .build(projectDir);

        assertTrue(stage3Called.get(), "Stage 3 should be attempted when Stages 1 and 2 fail");
    }

    @Test
    @DisplayName("classpath stages fall through via resolve until stage 3 wins")
    void classpathStagesFallThroughViaResolveUntilStage3Wins() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Path fakeJar = projectDir.resolve("stage3.jar");
        Files.writeString(fakeJar, "");
        List<String> calls = new ArrayList<>();

        ProjectBuildStage stage1 =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        calls.add("stage1");
                        return null;
                    }
                };
        DependencyResolutionStage stage2 =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        calls.add("stage2");
                        return null;
                    }
                };
        BuildFileParseStage stage3 =
                new BuildFileParseStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        calls.add("stage3");
                        return new ClasspathResolutionResult(
                                List.of(fakeJar), null, UsedExecutionStage.DIRECT_PARSE);
                    }
                };

        LstBuildResult result =
                new LstBuilder(
                                NoOpRunnerLogger.INSTANCE,
                                projectDir.resolve("cache"),
                                toolConfig,
                                stage1,
                                stage2,
                                stage3)
                        .build(projectDir);

        assertEquals(List.of("stage1", "stage2", "stage3"), calls);
        assertEquals(UsedExecutionStage.DIRECT_PARSE, result.executionDiagnostics().stageUsed());
        assertEquals(1, result.executionDiagnostics().resolvedJarCount());
    }

    @Test
    @DisplayName("parsing succeeds even when all classpath stages fail")
    void parsingSucceedsEvenWhenAllClasspathStagesFail() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        List<SourceFile> sources = lstBuilder().build(projectDir).sourceFiles();

        assertEquals(
                1,
                sources.size(),
                "Java file should be parsed even without classpath (Stage 4 fallback)");
    }

    // ─── Compile-on-demand (Stage 1 enhancement) ─────────────────────────────

    @Test
    @DisplayName("tryCompile is called when stage 1 succeeds but no class directories exist")
    void tryCompileIsCalledWhenStage1SucceedsButNoClassDirectoriesExist() throws Exception {
        AtomicBoolean tryCompileCalled = new AtomicBoolean(false);
        Path fakeJar = projectDir.resolve("fake.jar");
        Files.writeString(fakeJar, "");

        ProjectBuildStage trackingBuildTool2 =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public List<Path> extractClasspath(Path projectDir) {
                        return List.of(fakeJar);
                    }

                    @Override
                    public boolean tryCompile(Path projectDir) {
                        tryCompileCalled.set(true);
                        return false;
                    }
                };

        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        lstBuilder(trackingBuildTool2).build(projectDir);

        assertTrue(
                tryCompileCalled.get(),
                "tryCompile should be called when Stage 1 succeeds but class dirs are absent");
    }

    @Test
    @DisplayName("tryCompile is NOT called when class directories already exist")
    void tryCompileIsNOTCalledWhenClassDirectoriesAlreadyExist() throws Exception {
        AtomicBoolean tryCompileCalled = new AtomicBoolean(false);
        Path fakeJar = projectDir.resolve("fake.jar");
        Files.writeString(fakeJar, "");

        Files.createDirectories(projectDir.resolve("target/classes"));

        ProjectBuildStage trackingBuildTool2 =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public List<Path> extractClasspath(Path projectDir) {
                        return List.of(fakeJar);
                    }

                    @Override
                    public boolean tryCompile(Path projectDir) {
                        tryCompileCalled.set(true);
                        return false;
                    }
                };

        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        lstBuilder(trackingBuildTool2).build(projectDir);

        assertTrue(
                !tryCompileCalled.get(),
                "tryCompile should NOT be called when class directories already exist");
    }

    @Test
    @DisplayName("tryCompile failure is non-fatal and parsing continues")
    void tryCompileFailureIsNonFatalAndParsingContinues() throws Exception {
        Path fakeJar = projectDir.resolve("fake.jar");
        Files.writeString(fakeJar, "");

        ProjectBuildStage failingCompileTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public List<Path> extractClasspath(Path projectDir) {
                        return List.of(fakeJar);
                    }

                    @Override
                    public boolean tryCompile(Path projectDir) {
                        return false;
                    }
                };

        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        List<SourceFile> sources = lstBuilder(failingCompileTool).build(projectDir).sourceFiles();

        assertEquals(
                1, sources.size(), "Parsing should succeed even when tryCompile returns false");
    }

    @Test
    @DisplayName("class dirs produced by tryCompile are included in classpath")
    void classDirsProducedByTryCompileAreIncludedInClasspath() throws Exception {
        Path fakeJar = projectDir.resolve("fake.jar");
        Files.writeString(fakeJar, "");

        ProjectBuildStage compilingBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public List<Path> extractClasspath(Path projectDir) {
                        return List.of(fakeJar);
                    }

                    @Override
                    public boolean tryCompile(Path projectDir) {
                        try {
                            Files.createDirectories(projectDir.resolve("target/classes"));
                        } catch (IOException e) {
                            throw Unchecked.rethrow(e);
                        }
                        return true;
                    }
                };

        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        List<SourceFile> sources = lstBuilder(compilingBuildTool).build(projectDir).sourceFiles();

        assertEquals(
                1,
                sources.size(),
                "Parsing should succeed after tryCompile creates class directories");
    }

    @Test
    @DisplayName("tryCompile is NOT called when stage 1 returns null")
    void tryCompileIsNOTCalledWhenStage1ReturnsNull() throws Exception {
        AtomicBoolean tryCompileCalled = new AtomicBoolean(false);

        ProjectBuildStage nullReturningBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable List<Path> extractClasspath(Path projectDir) {
                        return null;
                    }

                    @Override
                    public boolean tryCompile(Path projectDir) {
                        tryCompileCalled.set(true);
                        return false;
                    }
                };

        lstBuilder(nullReturningBuildTool).build(projectDir);

        assertTrue(
                !tryCompileCalled.get(),
                "tryCompile should NOT be called when Stage 1 returns null");
    }

    // ─── Gradle DSL classpath resolution ─────────────────────────────────────

    @Test
    @DisplayName("resolveGradleDslClasspath returns empty list when no Gradle installation found")
    void resolveGradleDslClasspathReturnsEmptyListWhenNoGradleInstallationFound() throws Exception {
        LstBuilder builder = lstBuilder();
        Path emptyProject = Files.createTempDirectory("gradle-dsl-test-");
        try {
            String gradleHome = System.getenv("GRADLE_HOME");
            if (gradleHome == null || gradleHome.isBlank()) {
                Path distsRoot =
                        Path.of(System.getProperty("user.home")).resolve(".gradle/wrapper/dists");
                if (!distsRoot.toFile().exists()) {
                    List<Path> result = builder.resolveGradleDslClasspath(emptyProject);
                    assertTrue(result.isEmpty(), "Should return empty list when no Gradle found");
                }
            }
        } finally {
            deleteRecursively(emptyProject);
        }
    }

    @Test
    @DisplayName("resolveGradleDslClasspath finds distribution via wrapper properties")
    void resolveGradleDslClasspathFindsDistributionViaWrapperProperties() throws Exception {
        Path wrapperDir = projectDir.resolve("gradle/wrapper");
        Files.createDirectories(wrapperDir);
        Path distsRoot = Path.of(System.getProperty("user.home")).resolve(".gradle/wrapper/dists");
        String cachedVersion = null;
        if (distsRoot.toFile().exists()) {
            File[] candidates =
                    distsRoot
                            .toFile()
                            .listFiles(f -> f.isDirectory() && f.getName().startsWith("gradle-"));
            if (candidates != null && candidates.length > 0) {
                String name = candidates[0].getName();
                String withoutPrefix =
                        name.startsWith("gradle-") ? name.substring("gradle-".length()) : name;
                int lastDash = withoutPrefix.lastIndexOf('-');
                cachedVersion =
                        lastDash >= 0 ? withoutPrefix.substring(0, lastDash) : withoutPrefix;
            }
        }

        if (cachedVersion != null) {
            Files.writeString(
                    wrapperDir.resolve("gradle-wrapper.properties"),
                    "distributionUrl=https\\://services.gradle.org/distributions/gradle-"
                            + cachedVersion
                            + "-bin.zip\n");
            LstBuilder builder = lstBuilder();
            List<Path> jars = builder.resolveGradleDslClasspath(projectDir);
            assertTrue(!jars.isEmpty(), "Should find Gradle JARs for version " + cachedVersion);
            assertTrue(
                    jars.stream().allMatch(it -> it.toString().endsWith(".jar")),
                    "All resolved paths should be JARs");
        }
    }

    @Test
    @DisplayName("resolveGradleDslClasspath returns only lib/ JARs, not plugins or agents")
    void resolveGradleDslClasspathReturnsOnlyLibJARsNotPluginsOrAgents() {
        Path distsRoot = Path.of(System.getProperty("user.home")).resolve(".gradle/wrapper/dists");
        if (!distsRoot.toFile().exists()) {
            return;
        }

        LstBuilder builder = lstBuilder();
        List<Path> jars = builder.resolveGradleDslClasspath(projectDir);
        if (jars.isEmpty()) {
            return;
        }

        assertTrue(
                jars.stream().noneMatch(it -> it.toString().contains("/lib/plugins/")),
                "lib/plugins/ JARs should not be included");
        assertTrue(
                jars.stream().noneMatch(it -> it.toString().contains("/lib/agents/")),
                "lib/agents/ JARs should not be included");
    }

    // ─── Classpath empty warning ──────────────────────────────────────────────

    @Test
    @DisplayName("warn is emitted when classpath is empty and JVM source files are present")
    void warnIsEmittedWhenClasspathIsEmptyAndJVMSourceFilesArePresent() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        List<String> warnings = new ArrayList<>();
        RunnerLogger capturingLogger = new WarnCapturingLogger(warnings);

        lstBuilder(capturingLogger).build(projectDir);

        assertTrue(
                warnings.stream()
                        .anyMatch(it ->
                                it.contains("Classpath resolution failed across all 4 stages")),
                "Expected classpath-failure warning but got: " + warnings);
    }

    @Test
    @DisplayName("warn is NOT emitted when classpath is empty but no JVM source files are present")
    void warnIsNOTEmittedWhenClasspathIsEmptyButNoJVMSourceFilesArePresent() throws Exception {
        Files.writeString(projectDir.resolve("config.yaml"), "key: value");

        List<String> warnings = new ArrayList<>();
        RunnerLogger capturingLogger = new WarnCapturingLogger(warnings);

        lstBuilder(capturingLogger).build(projectDir);

        assertFalse(
                warnings.stream()
                        .anyMatch(it ->
                                it.contains("Classpath resolution failed across all 4 stages")),
                "Classpath-failure warning should not be emitted for non-JVM projects");
    }

    @Test
    @DisplayName("skips classpath stages 1-4 when no JVM sources collected")
    void skipsClasspathStages14WhenNoJVMSourcesCollected() throws Exception {
        // Project contains only YAML — no JVM source survives the file walk, so the four
        // classpath stages must be skipped entirely. Each stage's overrideable method
        // would record an invocation if called.
        Files.writeString(projectDir.resolve("config.yaml"), "key: value");

        AtomicInteger stage1Calls = new AtomicInteger();
        AtomicInteger stage2Calls = new AtomicInteger();
        AtomicInteger stage3Calls = new AtomicInteger();
        AtomicInteger stage4Calls = new AtomicInteger();

        ProjectBuildStage trackingBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable List<Path> extractClasspath(Path projectDir) {
                        stage1Calls.incrementAndGet();
                        return null;
                    }
                };
        DependencyResolutionStage trackingDepStage =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        stage2Calls.incrementAndGet();
                        return null;
                    }
                };
        BuildFileParseStage trackingBuildFileStage =
                new BuildFileParseStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        stage3Calls.incrementAndGet();
                        return null;
                    }
                };
        List<String> infoMessages = new ArrayList<>();
        RunnerLogger capturingLogger = new InfoCapturingLogger(infoMessages);
        LstBuilder builder =
                new LstBuilder(
                        capturingLogger,
                        projectDir.resolve("cache"),
                        toolConfig,
                        trackingBuildTool,
                        trackingDepStage,
                        trackingBuildFileStage,
                        it -> {
                            stage4Calls.incrementAndGet();
                            return new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE) {
                                @Override
                                public List<Path> findAvailableJars(
                                        List<String> declaredCoordinates) {
                                    return List.of();
                                }
                            };
                        });

        builder.build(projectDir);

        assertEquals(0, stage1Calls.get(), "Stage 1 must not be invoked when no JVM sources");
        assertEquals(0, stage2Calls.get(), "Stage 2 must not be invoked when no JVM sources");
        assertEquals(0, stage3Calls.get(), "Stage 3 must not be invoked when no JVM sources");
        assertEquals(0, stage4Calls.get(), "Stage 4 must not be invoked when no JVM sources");
        assertTrue(
                infoMessages.stream()
                        .anyMatch(it ->
                                it.contains(
                                        "No JVM source files in scope — skipping classpath"
                                                + " resolution stages.")),
                "Expected the stage-skip info log message; got: " + infoMessages);
    }

    @Test
    @DisplayName("warn is NOT emitted when stage 1 resolves a non-empty classpath")
    void warnIsNOTEmittedWhenStage1ResolvesANonEmptyClasspath() throws Exception {
        Path fakeJar = projectDir.resolve("fake.jar");
        Files.writeString(fakeJar, "");
        ProjectBuildStage successfulBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public List<Path> extractClasspath(Path projectDir) {
                        return List.of(fakeJar);
                    }
                };
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        List<String> warnings = new ArrayList<>();
        RunnerLogger capturingLogger = new WarnCapturingLogger(warnings);

        lstBuilder(successfulBuildTool, capturingLogger).build(projectDir);

        assertFalse(
                warnings.stream()
                        .anyMatch(it ->
                                it.contains("Classpath resolution failed across all 4 stages")),
                "Classpath-failure warning should not be emitted when stage 1 succeeds");
    }

    // ─── projectClassDirs — subproject support ────────────────────────────────

    @Test
    @DisplayName("projectClassDirs returns root Gradle class directories")
    void projectClassDirsReturnsRootGradleClassDirectories() throws Exception {
        Path classDir = projectDir.resolve("build/classes/kotlin/main");
        Files.createDirectories(classDir);

        List<Path> result = lstBuilder().projectClassDirs(projectDir);

        assertTrue(result.contains(classDir), "Should include root Gradle kotlin/main class dir");
    }

    @Test
    @DisplayName("projectClassDirs returns root Maven class directories")
    void projectClassDirsReturnsRootMavenClassDirectories() throws Exception {
        Path classDir = projectDir.resolve("target/classes");
        Files.createDirectories(classDir);

        List<Path> result = lstBuilder().projectClassDirs(projectDir);

        assertTrue(result.contains(classDir), "Should include root Maven target/classes");
    }

    @Test
    @DisplayName("projectClassDirs includes Gradle subproject class directories")
    void projectClassDirsIncludesGradleSubprojectClassDirectories() throws Exception {
        Path coreClassDir = projectDir.resolve("core/build/classes/kotlin/main");
        Files.createDirectories(coreClassDir);
        Path apiClassDir = projectDir.resolve("api/build/classes/java/main");
        Files.createDirectories(apiClassDir);

        List<Path> result = lstBuilder().projectClassDirs(projectDir);

        assertTrue(result.contains(coreClassDir), "Should include core subproject class dir");
        assertTrue(result.contains(apiClassDir), "Should include api subproject class dir");
    }

    @Test
    @DisplayName("projectClassDirs includes nested Gradle subproject class directories")
    void projectClassDirsIncludesNestedGradleSubprojectClassDirectories() throws Exception {
        Path nestedClassDir = projectDir.resolve("services/api/build/classes/java/main");
        Files.createDirectories(nestedClassDir);

        List<Path> result = lstBuilder().projectClassDirs(projectDir);

        assertTrue(
                result.contains(nestedClassDir),
                "Should include nested Gradle subproject class dir");
    }

    @Test
    @DisplayName("projectClassDirs includes Maven submodule class directories")
    void projectClassDirsIncludesMavenSubmoduleClassDirectories() throws Exception {
        Path moduleClassDir = projectDir.resolve("module-a/target/classes");
        Files.createDirectories(moduleClassDir);

        List<Path> result = lstBuilder().projectClassDirs(projectDir);

        assertTrue(
                result.contains(moduleClassDir), "Should include Maven submodule target/classes");
    }

    @Test
    @DisplayName("projectClassDirs excludes non-existent directories")
    void projectClassDirsExcludesNonExistentDirectories() {
        // No class dirs created at all
        List<Path> result = lstBuilder().projectClassDirs(projectDir);

        assertTrue(result.isEmpty(), "Should return empty list when no class dirs exist");
    }

    @Test
    @DisplayName("projectClassDirs does not scan hidden subdirectories")
    void projectClassDirsDoesNotScanHiddenSubdirectories() throws Exception {
        // Create a class dir inside a hidden subdirectory — should be ignored
        Path hiddenClassDir = projectDir.resolve(".hidden/build/classes/kotlin/main");
        Files.createDirectories(hiddenClassDir);

        List<Path> result = lstBuilder().projectClassDirs(projectDir);

        assertFalse(result.contains(hiddenClassDir), "Should not scan hidden subdirectories");
    }

    @Test
    @DisplayName("projectClassDirs excludes hidden directories at nested depth")
    void projectClassDirsExcludesHiddenDirectoriesAtNestedDepth() throws Exception {
        Path hiddenNestedClassDir =
                projectDir.resolve("services/.hidden/api/build/classes/java/main");
        Files.createDirectories(hiddenNestedClassDir);

        List<Path> result = lstBuilder().projectClassDirs(projectDir);

        assertFalse(
                result.contains(hiddenNestedClassDir),
                "Should ignore nested hidden directories when scanning class dirs");
    }

    // ─── Parse failure warnings ───────────────────────────────────────────────

    @Test
    @DisplayName("warn is emitted when a file fails to parse")
    void warnIsEmittedWhenAFileFailsToParse() throws Exception {
        // XML uses a strict SAX parser — truly invalid XML triggers ctx.getOnError()
        Files.writeString(projectDir.resolve("valid.xml"), "<root><item>ok</item></root>");
        Files.writeString(projectDir.resolve("broken.xml"), "<<< not xml at all >>>");

        List<String> warnings = new ArrayList<>();
        RunnerLogger capturingLogger = new WarnCapturingLogger(warnings);

        lstBuilder(capturingLogger).build(projectDir);

        assertTrue(
                warnings.stream().anyMatch(it -> it.startsWith("Parse warning:")),
                "Expected a 'Parse warning:' message but got: " + warnings);
    }

    @Test
    @DisplayName("parse failure warning includes the error reason")
    void parseFailureWarningIncludesTheErrorReason() throws Exception {
        Files.writeString(projectDir.resolve("broken.xml"), "<<< not xml at all >>>");

        List<String> warnings = new ArrayList<>();
        RunnerLogger capturingLogger = new WarnCapturingLogger(warnings);

        lstBuilder(capturingLogger).build(projectDir);

        String parseWarning =
                warnings.stream()
                        .filter(it -> it.startsWith("Parse warning:"))
                        .findFirst()
                        .orElse(null);
        assertNotNull(parseWarning, "Expected 'Parse warning:' but got: " + warnings);
        assertTrue(
                parseWarning.length() > "Parse warning: ".length(),
                "Warning should include a reason, got: " + parseWarning);
    }

    @Test
    @DisplayName("parse failure reports missing file path when file is dropped from parser output")
    void parseFailureReportsMissingFilePathWhenFileIsDroppedFromParserOutput() throws Exception {
        // XML uses a strict SAX parser that may drop invalid files from output
        Files.writeString(projectDir.resolve("valid.xml"), "<root/>");
        Files.writeString(projectDir.resolve("broken.xml"), "<<< not xml at all >>>");

        List<String> warnings = new ArrayList<>();
        RunnerLogger capturingLogger = new WarnCapturingLogger(warnings);

        List<SourceFile> sources = lstBuilder(capturingLogger).build(projectDir).sourceFiles();

        // If the XML parser drops the broken file, reportParseFailures should warn about it
        if (sources.size() == 1) {
            assertTrue(
                    warnings.stream().anyMatch(it -> it.contains("broken.xml")),
                    "When file is dropped, expected warning mentioning 'broken.xml' but got: "
                            + warnings);
        }
    }

    // ─── ExecutionDiagnostics ─────────────────────────────────────────────────

    @Test
    @DisplayName(
            "executionDiagnostics stageUsed is BUILD_TOOL and resolvedJarCount > 0 when stage 1"
                    + " succeeds")
    void executionDiagnosticsStageUsedIsBUILDTOOLAndResolvedJarCount0WhenStage1Succeeds()
            throws Exception {
        Path fakeJar = projectDir.resolve("fake.jar");
        Files.writeString(fakeJar, "");
        ProjectBuildStage successBuildTool =
                new ProjectBuildStage(NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public List<Path> extractClasspath(Path projectDir) {
                        return List.of(fakeJar);
                    }
                };
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        LstBuildResult lstBuildResult = lstBuilder(successBuildTool).build(projectDir);

        assertEquals(
                UsedExecutionStage.BUILD_TOOL,
                lstBuildResult.executionDiagnostics().stageUsed(),
                "Stage 1 success should set stageUsed to BUILD_TOOL");
        assertTrue(
                lstBuildResult.executionDiagnostics().resolvedJarCount() > 0,
                "resolvedJarCount should be > 0 when stage 1 returns JARs");
    }

    @Test
    @DisplayName(
            "executionDiagnostics stageUsed is null and resolvedJarCount is 0 when all stages"
                    + " empty")
    void executionDiagnosticsStageUsedIsNullAndResolvedJarCountIs0WhenAllStagesEmpty()
            throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        LstBuildResult lstBuildResult = lstBuilder().build(projectDir);

        assertNull(
                lstBuildResult.executionDiagnostics().stageUsed(),
                "All stages empty → stageUsed should be null (blind run)");
        assertEquals(
                0,
                lstBuildResult.executionDiagnostics().resolvedJarCount(),
                "All stages empty → resolvedJarCount should be 0");
    }

    @Test
    @DisplayName("executionDiagnostics parsedFileCount counts successfully parsed files")
    void executionDiagnosticsParsedFileCountCountsSuccessfullyParsedFiles() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Files.writeString(projectDir.resolve("config.yaml"), "key: value");

        LstBuildResult lstBuildResult = lstBuilder().build(projectDir);

        assertEquals(
                2,
                lstBuildResult.executionDiagnostics().parsedFileCount(),
                "Two parseable files should be counted as successfully parsed");
    }

    @Test
    @DisplayName("executionDiagnostics parsedFileCount is zero when everything is excluded")
    void executionDiagnosticsParsedFileCountIsZeroWhenEverythingIsExcluded() throws Exception {
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");
        Files.writeString(projectDir.resolve("config.yaml"), "key: value");

        LstBuildResult lstBuildResult =
                lstBuilder().build(projectDir, List.of("Hello.java", "config.yaml"));

        assertEquals(
                0,
                lstBuildResult.executionDiagnostics().parsedFileCount(),
                "Excluded files should leave a measured count of zero");
        assertTrue(
                lstBuildResult.executionDiagnostics().parseFailures().isEmpty(),
                "Empty scope should not look like a parse failure");
    }

    @Test
    @DisplayName("executionDiagnostics stageUsed is LOCAL_REPOSITORY when only stage 4 finds JARs")
    void executionDiagnosticsStageUsedIsLOCALREPOSITORYWhenOnlyStage4FindsJARs() throws Exception {
        Path fakeJar = projectDir.resolve("cached.jar");
        seedDependencyJar(fakeJar);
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
        BuildFileParseStage noOpBuildFileStage =
                new BuildFileParseStage(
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
        LstBuilder builderWithFakeStage4 =
                new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        failingBuildTool,
                        noOpDepStage,
                        noOpBuildFileStage,
                        dir -> {
                            assertEquals(projectDir, dir);
                            return new LocalRepositoryStage(projectDir, NoOpRunnerLogger.INSTANCE) {
                                @Override
                                public List<Path> findAvailableJars(
                                        List<String> declaredCoordinates) {
                                    return List.of(fakeJar);
                                }
                            };
                        });

        Files.writeString(
                projectDir.resolve("Hello.java"), "class Hello { fixture.CachedType value; }");
        LstBuildResult lstBuildResult = builderWithFakeStage4.build(projectDir);

        assertCachedTypeResolved(lstBuildResult);
        assertEquals(
                UsedExecutionStage.LOCAL_REPOSITORY,
                lstBuildResult.executionDiagnostics().stageUsed(),
                "Stage 4 with JARs → stageUsed should be LOCAL_REPOSITORY");
        assertEquals(
                1,
                lstBuildResult.executionDiagnostics().resolvedJarCount(),
                "Stage 4 with 1 JAR → resolvedJarCount should be 1");
    }

    // ─── Generic parser-level failure collection ─────────────────────────────

    /**
     * Builds a no-op DependencyResolutionStage with an in-tree cache. Used by helpers below that
     * construct anonymous {@link LstBuilder} subclasses.
     */
    private DependencyResolutionStage noOpDepStage() {
        return new DependencyResolutionStage(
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
    }

    private BuildFileParseStage noOpBuildFileStage() {
        return new BuildFileParseStage(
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
    }

    /**
     * Builds a {@link Parser} whose {@link Parser#parseInputs} returns whatever {@code behavior}
     * produces. The stub is generic — used to stand in for JavaParser / XmlParser etc. in tests.
     */
    private static Parser stubParser(
            BiFunction<List<Parser.Input>, @Nullable Path, List<SourceFile>> behavior) {
        return new Parser() {
            @Override
            public Stream<SourceFile> parseInputs(
                    Iterable<Parser.Input> sources,
                    @Nullable Path relativeTo,
                    ExecutionContext ctx) {
                List<Parser.Input> inputs = new ArrayList<>();
                sources.forEach(inputs::add);
                return behavior.apply(inputs, relativeTo).stream();
            }

            @Override
            public boolean accept(Path path) {
                return true;
            }

            @Override
            public Path sourcePathFromSourceText(Path prefix, String sourceCode) {
                return prefix.resolve("Synthetic.java");
            }
        };
    }

    /** Builds an {@link LstBuilder} whose Java parser factory returns {@code stub}. */
    private LstBuilder lstBuilderWithJavaStub(Parser stub) {
        return new LstBuilder(
                NoOpRunnerLogger.INSTANCE,
                projectDir.resolve("cache"),
                toolConfig,
                failingBuildTool,
                noOpDepStage(),
                noOpBuildFileStage()) {
            @Override
            protected Parser buildJavaParser(List<Path> classpath, JavaTypeCache typeCache) {
                return stub;
            }
        };
    }

    @Test
    @DisplayName("ParseError SourceFile in parser output is recorded as a ParseFailure")
    void parseErrorSourceFileInParserOutputIsRecordedAsAParseFailure() throws Exception {
        Files.writeString(projectDir.resolve("Broken.java"), "class Broken { /* unterminated");

        LstBuilder builder =
                lstBuilderWithJavaStub(
                        stubParser((inputs, relativeTo) -> {
                            Parser.Input input = single(inputs);
                            Path rel =
                                    (relativeTo != null ? relativeTo : projectDir)
                                            .relativize(input.getPath())
                                            .normalize();
                            Markers markers =
                                    Markers.EMPTY.addIfAbsent(
                                            new ParseExceptionResult(
                                                    UUID.randomUUID(),
                                                    "JavaParser",
                                                    "ParseException",
                                                    "unterminated comment",
                                                    null));
                            return List.of(
                                    new ParseError(
                                            UUID.randomUUID(),
                                            markers,
                                            rel,
                                            null,
                                            null,
                                            false,
                                            null,
                                            "class Broken { /* unterminated",
                                            null));
                        }));

        LstBuildResult result = builder.build(projectDir);

        List<ParseFailure> failures = result.executionDiagnostics().parseFailures();
        assertEquals(1, failures.size(), "Exactly one ParseFailure should be recorded");
        ParseFailure failure = single(failures);
        assertEquals("Broken.java", failure.path());
        assertEquals("JavaParser", failure.parser());
        assertTrue(
                failure.reason().toLowerCase(Locale.ROOT).contains("unterminated"),
                "Reason should reflect the ParseExceptionResult message, got: " + failure.reason());
        // ParseError SourceFile still lives in the LST so callers can inspect it.
        assertTrue(
                result.sourceFiles().stream().anyMatch(it -> it instanceof ParseError),
                "ParseError SourceFile should remain in the LST");
        assertEquals(
                0,
                result.executionDiagnostics().parsedFileCount(),
                "ParseError stubs should not be counted as successfully parsed files");
    }

    @Test
    @DisplayName("silently dropped Java input is recorded as a ParseFailure")
    void silentlyDroppedJavaInputIsRecordedAsAParseFailure() throws Exception {
        Files.writeString(projectDir.resolve("Kept.java"), "class Kept {}");
        Files.writeString(projectDir.resolve("Dropped.java"), "class Dropped {}");

        LstBuilder builder =
                lstBuilderWithJavaStub(
                        stubParser((inputs, relativeTo) ->
                                // Drop "Dropped.java" entirely; return only "Kept.java"
                                // as a ParseError stub so we have a valid SourceFile for
                                // the kept input.
                                inputs.stream()
                                        .filter(it ->
                                                it.getPath()
                                                        .getFileName()
                                                        .toString()
                                                        .equals("Kept.java"))
                                        .map(input ->
                                                (SourceFile)
                                                        new ParseError(
                                                                UUID.randomUUID(),
                                                                Markers.EMPTY,
                                                                projectDir
                                                                        .relativize(input.getPath())
                                                                        .normalize(),
                                                                null,
                                                                null,
                                                                false,
                                                                null,
                                                                "class Kept {}",
                                                                null))
                                        .toList()));

        LstBuildResult result = builder.build(projectDir);

        List<ParseFailure> dropFailures =
                result.executionDiagnostics().parseFailures().stream()
                        .filter(it -> it.path().equals("Dropped.java"))
                        .toList();
        assertEquals(1, dropFailures.size(), "Dropped.java should be recorded once");
        assertEquals("JavaParser", single(dropFailures).parser());
        assertTrue(
                single(dropFailures).reason().toLowerCase(Locale.ROOT).contains("dropped"),
                "Drop reason should mention 'dropped', got: " + single(dropFailures).reason());
    }

    @Test
    @DisplayName("thrown exception from a parser is recorded and the build continues")
    void thrownExceptionFromAParserIsRecordedAndTheBuildContinues() throws Exception {
        Files.writeString(projectDir.resolve("Boom.java"), "class Boom {}");
        Files.writeString(projectDir.resolve("config.yaml"), "key: value");

        LstBuilder builder =
                lstBuilderWithJavaStub(
                        stubParser((inputs, relativeTo) -> {
                            throw new IllegalStateException("boom");
                        }));

        LstBuildResult result = builder.build(projectDir);

        List<ParseFailure> javaFailures =
                result.executionDiagnostics().parseFailures().stream()
                        .filter(it -> it.parser().equals("JavaParser"))
                        .toList();
        assertEquals(
                1,
                javaFailures.size(),
                "One ParseFailure per .java input should be recorded when the parser throws");
        assertEquals("Boom.java", single(javaFailures).path());
        assertTrue(
                single(javaFailures).reason().contains("boom"),
                "Reason should contain the exception message, got: "
                        + single(javaFailures).reason());
        // The YAML file must still be parsed — the JavaParser throw must not abort the build.
        assertTrue(
                result.sourceFiles().stream()
                        .anyMatch(it -> it.getSourcePath().toString().endsWith("config.yaml")),
                "config.yaml should still be parsed when JavaParser throws");
    }

    @Test
    @DisplayName("executionDiagnostics parsedFileCount is zero when every file fails parsing")
    void executionDiagnosticsParsedFileCountIsZeroWhenEveryFileFailsParsing() throws Exception {
        Files.writeString(projectDir.resolve("Boom.java"), "class Boom {}");

        LstBuilder builder =
                lstBuilderWithJavaStub(
                        stubParser((inputs, relativeTo) -> {
                            throw new IllegalStateException("boom");
                        }));

        LstBuildResult result = builder.build(projectDir);

        assertEquals(
                0,
                result.executionDiagnostics().parsedFileCount(),
                "A total parse wipeout should be distinguishable from a no-op recipe run");
        assertTrue(
                !result.executionDiagnostics().parseFailures().isEmpty(),
                "A total parse wipeout should carry at least one parse failure");
    }

    @Test
    @DisplayName("Gradle DSL parser failure records a GradleParser ParseFailure and falls back")
    void gradleDSLParserFailureRecordsAGradleParserParseFailureAndFallsBack() throws Exception {
        Files.writeString(projectDir.resolve("build.gradle.kts"), "plugins { id(\"java\") }");

        LstBuilder builder =
                new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        failingBuildTool,
                        noOpDepStage(),
                        noOpBuildFileStage()) {
                    @Override
                    protected GradleParser buildGradleKtsParser(
                            List<Path> classpath,
                            List<Path> gradleDslClasspath,
                            JavaTypeCache typeCache) {
                        throw new IllegalStateException("gradle ktS parser boom");
                    }
                };

        LstBuildResult result = builder.build(projectDir);

        List<ParseFailure> gradleFailures =
                result.executionDiagnostics().parseFailures().stream()
                        .filter(it -> it.parser().equals("GradleParser"))
                        .toList();
        assertEquals(
                1, gradleFailures.size(), "GradleParser failure should be recorded exactly once");
        assertEquals("build.gradle.kts", single(gradleFailures).path());
        // The fallback KotlinParser should still produce a SourceFile for the script.
        assertTrue(
                result.sourceFiles().stream()
                        .anyMatch(it -> it.getSourcePath().toString().endsWith("build.gradle.kts")),
                "Fallback parser should still place build.gradle.kts in the LST");
    }

    @Test
    @DisplayName("ParseError in MavenParser output is recorded even when no exception is thrown")
    void parseErrorInMavenParserOutputIsRecordedEvenWhenNoExceptionIsThrown() throws Exception {
        // Regression test for the case where MavenParser returns a ParseError SourceFile
        // (or silently drops a pom) without throwing. The Maven path used to skip the
        // failure scan and miss these cases.
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>silent</artifactId>
                  <version>1.0.0</version>
                </project>\
                """);

        LstBuilder builder =
                new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        failingBuildTool,
                        noOpDepStage(),
                        noOpBuildFileStage()) {
                    @Override
                    protected MavenParser buildMavenParser() {
                        return new MavenParser(List.of(), Map.of(), false) {
                            @Override
                            public Stream<SourceFile> parseInputs(
                                    Iterable<Parser.Input> sources,
                                    @Nullable Path relativeTo,
                                    ExecutionContext ctx) {
                                // Return a ParseError instead of an Xml.Document, no throw.
                                Path cwd =
                                        relativeTo != null
                                                ? relativeTo
                                                : LstBuilderTest.this.projectDir;
                                List<SourceFile> out = new ArrayList<>();
                                for (Parser.Input input : sources) {
                                    Path rel = cwd.relativize(input.getPath()).normalize();
                                    Markers markers =
                                            Markers.EMPTY.addIfAbsent(
                                                    new ParseExceptionResult(
                                                            UUID.randomUUID(),
                                                            "MavenParser",
                                                            "ParseException",
                                                            "malformed pom marker",
                                                            null));
                                    out.add(
                                            new ParseError(
                                                    UUID.randomUUID(),
                                                    markers,
                                                    rel,
                                                    null,
                                                    null,
                                                    false,
                                                    null,
                                                    "<project/>",
                                                    null));
                                }
                                return out.stream();
                            }
                        };
                    }
                };

        LstBuildResult result = builder.build(projectDir);

        List<ParseFailure> mavenFailures =
                result.executionDiagnostics().parseFailures().stream()
                        .filter(it -> it.parser().equals("MavenParser"))
                        .toList();
        assertEquals(
                1,
                mavenFailures.size(),
                "MavenParser ParseError output should be recorded as a ParseFailure");
        assertEquals("pom.xml", single(mavenFailures).path());
        assertTrue(
                single(mavenFailures).reason().contains("malformed pom marker"),
                "Reason should reflect the ParseExceptionResult message");
    }

    @Test
    @DisplayName("fatal Errors propagate instead of being recorded as ParseFailure")
    void fatalErrorsPropagateInsteadOfBeingRecordedAsParseFailure() throws Exception {
        // OutOfMemoryError / StackOverflowError signal an invalid JVM state.
        // Continuing the build would emit misleading results.
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        LstBuilder builder =
                lstBuilderWithJavaStub(
                        stubParser((inputs, relativeTo) -> {
                            throw new OutOfMemoryError("simulated");
                        }));

        Throwable thrown = runCatching(() -> builder.build(projectDir));

        assertNotNull(thrown, "Fatal Error must not be swallowed by parseAndRecord");
        assertTrue(
                thrown instanceof OutOfMemoryError && "simulated".equals(thrown.getMessage()),
                "Expected OutOfMemoryError to propagate, got: " + thrown);
    }

    @Test
    @DisplayName("pom that also fails XmlParser produces two ParseFailure entries")
    void pomThatAlsoFailsXmlParserProducesTwoParseFailureEntries() throws Exception {
        Files.writeString(
                projectDir.resolve("pom.xml"),
                """
                <project>
                  <modelVersion>4.0.0</modelVersion>
                  <groupId>com.example</groupId>
                  <artifactId>bad</artifactId>
                  <version>1.0.0</version>
                </project>\
                """);

        LstBuilder builder =
                new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        failingBuildTool,
                        noOpDepStage(),
                        noOpBuildFileStage()) {
                    @Override
                    protected MavenParser buildMavenParser() {
                        return new MavenParser(List.of(), Map.of(), false) {
                            @Override
                            public Stream<SourceFile> parseInputs(
                                    Iterable<Parser.Input> sources,
                                    @Nullable Path relativeTo,
                                    ExecutionContext ctx) {
                                throw new IllegalArgumentException(
                                        "Illegal character in path at index 7: pom.xml",
                                        new URISyntaxException("bad", "Illegal character"));
                            }
                        };
                    }

                    @Override
                    protected Parser buildXmlParser() {
                        return stubParser((inputs, relativeTo) -> {
                            throw new IllegalStateException("xml parser boom");
                        });
                    }
                };

        LstBuildResult result = builder.build(projectDir);

        List<ParseFailure> pomFailures =
                result.executionDiagnostics().parseFailures().stream()
                        .filter(it -> it.path().equals("pom.xml"))
                        .toList();
        assertEquals(
                2,
                pomFailures.size(),
                "Both MavenParser and XmlParser failures should be recorded for the same pom");
        assertTrue(
                pomFailures.stream().anyMatch(it -> it.parser().equals("MavenParser")),
                "MavenParser failure should be present");
        assertTrue(
                pomFailures.stream().anyMatch(it -> it.parser().equals("XmlParser")),
                "XmlParser fallback failure should be present");
    }

    @Test
    @DisplayName("malformed Maven coords from stages bubble up as parseFailures")
    void malformedMavenCoordsFromStagesBubbleUpAsParseFailures() throws Exception {
        // Stage 2 stub records two malformed coordinates via the new failure-sink
        // overload. Stage 3 is no-op. The integration test confirms that LstBuilder
        // threads its parseFailures accumulator into both stages.
        Files.writeString(projectDir.resolve("Hello.java"), "class Hello {}");

        DependencyResolutionStage depStageStub =
                new DependencyResolutionStage(
                        AetherContext.build(
                                projectDir.resolve("cache").resolve("repository"),
                                NoOpRunnerLogger.INSTANCE),
                        NoOpRunnerLogger.INSTANCE) {
                    @Override
                    public @Nullable ClasspathResolutionResult resolve(
                            Path projectDir, List<ParseFailure> parseFailures) {
                        parseFailures.add(
                                new ParseFailure(
                                        "com.example:bad name:1.0",
                                        "illegal Maven coordinate",
                                        "DependencyResolutionStage"));
                        parseFailures.add(
                                new ParseFailure(
                                        "com.example:also bad:2.0",
                                        "illegal Maven coordinate",
                                        "DependencyResolutionStage"));
                        return null;
                    }
                };

        LstBuilder builder =
                new LstBuilder(
                        NoOpRunnerLogger.INSTANCE,
                        projectDir.resolve("cache"),
                        toolConfig,
                        failingBuildTool,
                        depStageStub,
                        noOpBuildFileStage());

        LstBuildResult result = builder.build(projectDir);

        List<ParseFailure> coordFailures =
                result.executionDiagnostics().parseFailures().stream()
                        .filter(it -> it.parser().equals("DependencyResolutionStage"))
                        .toList();
        assertEquals(
                2,
                coordFailures.size(),
                "Both malformed coordinates from Stage 2 should appear in ExecutionDiagnostics");
        assertTrue(
                coordFailures.stream()
                        .anyMatch(it -> it.path().equals("com.example:bad name:1.0")));
        assertTrue(
                coordFailures.stream()
                        .anyMatch(it -> it.path().equals("com.example:also bad:2.0")));
    }

    @Test
    @DisplayName("default Stage 4 factory selects a seeded project-local cache")
    void defaultStage4FactorySelectsASeededProjectLocalCache() throws Exception {
        String group = "fixture." + UUID.randomUUID();
        Path jarDir = projectDir.resolve(".m2/repository/" + group.replace('.', '/') + "/lib/1.0");
        Files.createDirectories(jarDir);
        Path jar = jarDir.resolve("lib-1.0.jar");
        seedDependencyJar(jar);
        Files.writeString(
                projectDir.resolve("build.gradle"),
                "dependencies { implementation '" + group + ":lib:1.0' }");
        Files.writeString(
                projectDir.resolve("Hello.java"), "class Hello { fixture.CachedType value; }");

        // Deliberately omit the factory parameter to exercise the production default
        // through both Kotlin default arguments and the existing Java constructor.
        List<LstBuilder> builders =
                List.of(
                        new LstBuilder(
                                NoOpRunnerLogger.INSTANCE,
                                projectDir.resolve("cache"),
                                toolConfig,
                                failingBuildTool,
                                noOpDepStage(),
                                noOpBuildFileStage()),
                        JavaLstBuilderFixture.create(
                                NoOpRunnerLogger.INSTANCE,
                                projectDir.resolve("cache"),
                                toolConfig,
                                AetherContext.build(
                                        projectDir.resolve("cache/repository"),
                                        NoOpRunnerLogger.INSTANCE),
                                failingBuildTool,
                                noOpDepStage(),
                                noOpBuildFileStage()));
        for (LstBuilder builder : builders) {
            LstBuildResult result = builder.build(projectDir, List.of("build.gradle"));
            assertCachedTypeResolved(result);
            assertEquals(
                    UsedExecutionStage.LOCAL_REPOSITORY, result.executionDiagnostics().stageUsed());
            assertEquals(1, result.executionDiagnostics().resolvedJarCount());
        }
    }

    // ─── Helpers for Kotlin standard-library idioms ───────────────────────────

    private static List<String> pathsOf(List<SourceFile> sources) {
        return sources.stream().map(it -> it.getSourcePath().toString()).toList();
    }

    /** Kotlin {@code single()}: the only element, or an exception for zero or several elements. */
    private static <T> T single(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        if (list.size() > 1) {
            throw new IllegalArgumentException("List has more than one element.");
        }
        return list.get(0);
    }

    /** Kotlin {@code first()}. */
    private static <T> T first(List<T> list) {
        if (list.isEmpty()) {
            throw new NoSuchElementException("List is empty.");
        }
        return list.get(0);
    }

    /** Kotlin {@code first { predicate }}. */
    private static <T> T first(List<T> list, Predicate<T> predicate) {
        for (T element : list) {
            if (predicate.test(element)) {
                return element;
            }
        }
        throw new NoSuchElementException("Collection contains no element matching the predicate.");
    }

    /** Kotlin {@code runCatching { }.exceptionOrNull()}: catches every {@link Throwable}. */
    private static @Nullable Throwable runCatching(Executable block) {
        try {
            block.execute();
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

    /** Best-effort recursive delete, as Kotlin's {@code File.deleteRecursively()}. */
    private static boolean deleteRecursively(Path root) {
        if (!Files.exists(root)) {
            return true;
        }
        boolean[] ok = {true};
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException e) {
                            ok[0] = false;
                        }
                    });
        } catch (IOException | RuntimeException e) {
            return false;
        }
        return ok[0];
    }

    /** {@code object : RunnerLogger by NoOpRunnerLogger} capturing {@code warn}. */
    private static final class WarnCapturingLogger implements RunnerLogger {
        private final List<String> warnings;

        WarnCapturingLogger(List<String> warnings) {
            this.warnings = warnings;
        }

        @Override
        public void lifecycle(String message) {}

        @Override
        public void info(String message) {}

        @Override
        public void debug(String message) {}

        @Override
        public void warn(String message) {
            warnings.add(message);
        }

        @Override
        public void error(String message, @Nullable Throwable cause) {}
    }

    /** {@code object : RunnerLogger by NoOpRunnerLogger} capturing {@code info}. */
    private static final class InfoCapturingLogger implements RunnerLogger {
        private final List<String> infoMessages;

        InfoCapturingLogger(List<String> infoMessages) {
            this.infoMessages = infoMessages;
        }

        @Override
        public void lifecycle(String message) {}

        @Override
        public void info(String message) {
            infoMessages.add(message);
        }

        @Override
        public void debug(String message) {}

        @Override
        public void warn(String message) {}

        @Override
        public void error(String message, @Nullable Throwable cause) {}
    }
}
