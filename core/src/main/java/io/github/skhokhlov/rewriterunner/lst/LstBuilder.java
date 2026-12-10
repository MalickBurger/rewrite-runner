package io.github.skhokhlov.rewriterunner.lst;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.ExecutionDiagnostics;
import io.github.skhokhlov.rewriterunner.ParseFailure;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.apply.WriteOutcome;
import io.github.skhokhlov.rewriterunner.config.ToolConfig;
import io.github.skhokhlov.rewriterunner.lst.utils.ClasspathResolutionResult;
import io.github.skhokhlov.rewriterunner.lst.utils.GradleDslClasspathResolver;
import io.github.skhokhlov.rewriterunner.lst.utils.MarkerFactory;
import io.github.skhokhlov.rewriterunner.lst.utils.ProjectClassDirs;
import io.github.skhokhlov.rewriterunner.lst.utils.StaticBuildFileParser;
import io.github.skhokhlov.rewriterunner.lst.utils.VersionDetector;

import org.jspecify.annotations.Nullable;
import org.openrewrite.DelegatingExecutionContext;
import org.openrewrite.ExecutionContext;
import org.openrewrite.InMemoryExecutionContext;
import org.openrewrite.ParseExceptionResult;
import org.openrewrite.Parser;
import org.openrewrite.SourceFile;
import org.openrewrite.gradle.GradleParser;
import org.openrewrite.groovy.GroovyParser;
import org.openrewrite.java.JavaParser;
import org.openrewrite.java.internal.JavaTypeCache;
import org.openrewrite.java.marker.JavaSourceSet;
import org.openrewrite.kotlin.KotlinParser;
import org.openrewrite.marker.BuildTool;
import org.openrewrite.marker.GitProvenance;
import org.openrewrite.marker.Markers;
import org.openrewrite.marker.OperatingSystemProvenance;
import org.openrewrite.marker.ci.BuildEnvironment;
import org.openrewrite.maven.MavenParser;
import org.openrewrite.tree.ParseError;
import org.openrewrite.xml.XmlParser;

import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Orchestrates the 4-stage LST building pipeline and multi-language file parsing.
 *
 * <p><b>Classpath resolution (4 stages)</b> — runs once per {@link #build} invocation and the
 * result is shared by all JVM language parsers (Java, Kotlin, Groovy):
 *
 * <ul>
 *   <li>Stage 1 — {@link ProjectBuildStage} Run the project's own build tool (Maven/Gradle) to
 *       extract the compile classpath.
 *   <li>Stage 2 — {@link DependencyResolutionStage} Run {@code mvn dependency:tree} / {@code gradle
 *       dependencies} subprocesses and resolve via Maven Resolver.
 *   <li>Stage 3 — {@link BuildFileParseStage} Parse build files statically and resolve via Maven
 *       Resolver POM traversal.
 *   <li>Stage 4 — {@link LocalRepositoryStage} Scan {@code ~/.m2} / {@code ~/.gradle/caches} for
 *       already-cached JARs matching declared deps.
 * </ul>
 *
 * <p><b>Gradle DSL classpath</b> — an additional classpath resolved from the Gradle installation
 * (via {@code GRADLE_HOME}, the project's Gradle wrapper, or {@code ~/.gradle/wrapper/dists/}) is
 * added on top of the regular classpath exclusively for Gradle script files:
 *
 * <ul>
 *   <li>{@code .gradle} — Groovy DSL build scripts
 *   <li>{@code *.gradle.kts} — Kotlin DSL build scripts (e.g. {@code build.gradle.kts}, {@code
 *       settings.gradle.kts})
 * </ul>
 *
 * <p>Plain {@code .kt} sources and non-Gradle {@code .kts} scripts receive only the regular project
 * classpath.
 *
 * <p><b>Java/Kotlin version detection</b> — each {@code .java}, {@code .kt}, and {@code .kts}
 * source file receives a {@link org.openrewrite.java.marker.JavaVersion} marker whose {@code
 * sourceCompatibility}/{@code targetCompatibility} values reflect the <b>nearest</b> build
 * descriptor found by walking up from the file's own directory toward {@link #build}'s {@code
 * projectDir}. See {@link io.github.skhokhlov.rewriterunner.lst.utils.VersionDetector} for the full
 * algorithm.
 *
 * <p><b>Maven POM parsing</b> — {@code pom.xml} files are routed to {@link
 * org.openrewrite.maven.MavenParser}, producing {@code Xml.Document} nodes annotated with {@link
 * org.openrewrite.maven.tree.MavenResolutionResult} and related Maven markers. All other {@code
 * *.xml} files use {@link org.openrewrite.xml.XmlParser}.
 */
public class LstBuilder {
    private final RunnerLogger logger;
    private final Path cacheDir;
    private final ToolConfig toolConfig;
    private final AetherContext aetherContext;
    private final ProjectBuildStage projectBuildStage;
    private final DependencyResolutionStage depResolutionStage;
    private final BuildFileParseStage buildFileParseStage;
    private final Function<Path, LocalRepositoryStage> localRepositoryStageFactory;

    private ParserRegistry parserRegistry;
    private boolean specializedOnly;

    private final VersionDetector versionDetector;
    private final StaticBuildFileParser staticParser;
    private final GradleDslClasspathResolver gradleDslClasspathResolver;
    private final MarkerFactory markerFactory;
    private final List<ClasspathStage> classpathStages;

    public LstBuilder(RunnerLogger logger, Path cacheDir, ToolConfig toolConfig) {
        this(logger, cacheDir, toolConfig, defaultAetherContext(logger, toolConfig));
    }

    public LstBuilder(
            RunnerLogger logger,
            Path cacheDir,
            ToolConfig toolConfig,
            AetherContext aetherContext) {
        this(
                logger,
                cacheDir,
                toolConfig,
                aetherContext,
                new ProjectBuildStage(logger, toolConfig.subprocessRunTimeout()));
    }

    public LstBuilder(
            RunnerLogger logger,
            Path cacheDir,
            ToolConfig toolConfig,
            AetherContext aetherContext,
            ProjectBuildStage projectBuildStage) {
        this(
                logger,
                cacheDir,
                toolConfig,
                aetherContext,
                projectBuildStage,
                new DependencyResolutionStage(
                        aetherContext, logger, toolConfig.subprocessRunTimeout()));
    }

    public LstBuilder(
            RunnerLogger logger,
            Path cacheDir,
            ToolConfig toolConfig,
            AetherContext aetherContext,
            ProjectBuildStage projectBuildStage,
            DependencyResolutionStage depResolutionStage) {
        this(
                logger,
                cacheDir,
                toolConfig,
                aetherContext,
                projectBuildStage,
                depResolutionStage,
                new BuildFileParseStage(aetherContext, logger));
    }

    public LstBuilder(
            RunnerLogger logger,
            Path cacheDir,
            ToolConfig toolConfig,
            AetherContext aetherContext,
            ProjectBuildStage projectBuildStage,
            DependencyResolutionStage depResolutionStage,
            BuildFileParseStage buildFileParseStage) {
        this(
                logger,
                cacheDir,
                toolConfig,
                aetherContext,
                projectBuildStage,
                depResolutionStage,
                buildFileParseStage,
                dir -> new LocalRepositoryStage(dir, logger));
    }

    // NOTE(java-port): the overloads below stand in for Kotlin named-argument calls that skip the
    // defaulted aetherContext; the default context is built exactly as the Kotlin default was.

    public LstBuilder(
            RunnerLogger logger,
            Path cacheDir,
            ToolConfig toolConfig,
            ProjectBuildStage projectBuildStage) {
        this(
                logger,
                cacheDir,
                toolConfig,
                defaultAetherContext(logger, toolConfig),
                projectBuildStage);
    }

    public LstBuilder(
            RunnerLogger logger,
            Path cacheDir,
            ToolConfig toolConfig,
            ProjectBuildStage projectBuildStage,
            DependencyResolutionStage depResolutionStage) {
        this(
                logger,
                cacheDir,
                toolConfig,
                defaultAetherContext(logger, toolConfig),
                projectBuildStage,
                depResolutionStage);
    }

    public LstBuilder(
            RunnerLogger logger,
            Path cacheDir,
            ToolConfig toolConfig,
            ProjectBuildStage projectBuildStage,
            DependencyResolutionStage depResolutionStage,
            BuildFileParseStage buildFileParseStage) {
        this(
                logger,
                cacheDir,
                toolConfig,
                defaultAetherContext(logger, toolConfig),
                projectBuildStage,
                depResolutionStage,
                buildFileParseStage);
    }

    public LstBuilder(
            RunnerLogger logger,
            Path cacheDir,
            ToolConfig toolConfig,
            ProjectBuildStage projectBuildStage,
            DependencyResolutionStage depResolutionStage,
            BuildFileParseStage buildFileParseStage,
            Function<Path, LocalRepositoryStage> localRepositoryStageFactory) {
        this(
                logger,
                cacheDir,
                toolConfig,
                defaultAetherContext(logger, toolConfig),
                projectBuildStage,
                depResolutionStage,
                buildFileParseStage,
                localRepositoryStageFactory);
    }

    /**
     * @param localRepositoryStageFactory Creates Stage 4 for the current project directory, only
     *     when stages 1–3 do not resolve a classpath. Defaults to local Maven/Gradle cache lookup.
     */
    public LstBuilder(
            RunnerLogger logger,
            Path cacheDir,
            ToolConfig toolConfig,
            AetherContext aetherContext,
            ProjectBuildStage projectBuildStage,
            DependencyResolutionStage depResolutionStage,
            BuildFileParseStage buildFileParseStage,
            Function<Path, LocalRepositoryStage> localRepositoryStageFactory) {
        this.logger = logger;
        this.cacheDir = cacheDir;
        this.toolConfig = toolConfig;
        this.aetherContext = aetherContext;
        this.projectBuildStage = projectBuildStage;
        this.depResolutionStage = depResolutionStage;
        this.buildFileParseStage = buildFileParseStage;
        this.localRepositoryStageFactory = localRepositoryStageFactory;
        this.parserRegistry = new ParserRegistry(BuiltinParserProviders.registrations());
        this.specializedOnly = false;
        this.versionDetector = new VersionDetector(logger);
        this.staticParser = new StaticBuildFileParser(logger);
        this.gradleDslClasspathResolver = new GradleDslClasspathResolver(logger, versionDetector);
        this.markerFactory =
                new MarkerFactory(
                        logger, staticParser, versionDetector, toolConfig.subprocessRunTimeout());

        projectBuildStage.useGradleProjectDataCollector(
                depResolutionStage::collectGradleProjectData);
        this.classpathStages =
                List.of(
                        projectBuildStage,
                        depResolutionStage,
                        buildFileParseStage,
                        new LocalRepositoryClasspathStage());
    }

    // NOTE(java-port): the Kotlin default value of the aetherContext constructor parameter.
    private static AetherContext defaultAetherContext(RunnerLogger logger, ToolConfig toolConfig) {
        return AetherContext.build(
                Paths.get(System.getProperty("user.home"), ".m2", "repository"),
                toolConfig.resolvedArtifactRepositories(),
                toolConfig.artifactResolverConnectTimeout(),
                toolConfig.artifactResolverRequestTimeout(),
                toolConfig.artifactDownloadThreads(),
                List.of(),
                toolConfig.includeMavenCentral(),
                logger);
    }

    /** Internal API: not part of the supported library surface. */
    public final LstBuilder withParserRegistrations(List<ParserRegistration> registrations) {
        return withParserRegistrations(registrations, false);
    }

    /** Internal API: not part of the supported library surface. */
    public final LstBuilder withParserRegistrations(
            List<ParserRegistration> registrations, boolean specializedOnly) {
        parserRegistry = new ParserRegistry(registrations);
        this.specializedOnly = specializedOnly;
        return this;
    }

    // ─── Thin delegation methods for backward-compatible test access ──────────

    /**
     * Exposed for {@code GradleVersionParsingTest} — delegates to {@link VersionDetector}.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public final @Nullable String parseGradleVersionFromWrapper(Path wrapperProps) {
        return versionDetector.parseGradleVersionFromWrapper(wrapperProps);
    }

    /**
     * Exposed for {@code LstBuilderTest} Gradle DSL tests — delegates to {@link
     * GradleDslClasspathResolver}.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public final List<Path> resolveGradleDslClasspath(Path projectDir) {
        return gradleDslClasspathResolver.resolveGradleDslClasspath(projectDir);
    }

    /**
     * {@link #build(Path, List, List, Set, ExecutionContext)} with the configured {@code
     * parse.excludePaths}, the default plain-text masks, no extension restriction and a default
     * execution context.
     */
    public final LstBuildResult build(Path projectDir) {
        return build(projectDir, toolConfig.parse().excludePaths());
    }

    /**
     * {@link #build(Path, List, List, Set, ExecutionContext)} with the default plain-text masks, no
     * extension restriction and a default execution context.
     */
    public final LstBuildResult build(Path projectDir, List<String> excludePaths) {
        return build(projectDir, excludePaths, List.of());
    }

    /**
     * {@link #build(Path, List, List, Set, ExecutionContext)} with no extension restriction and a
     * default execution context.
     */
    public final LstBuildResult build(
            Path projectDir, List<String> excludePaths, List<String> plainTextMasks) {
        return build(projectDir, excludePaths, plainTextMasks, Set.of());
    }

    /**
     * {@link #build(Path, List, List, Set, ExecutionContext)} with the configured {@code
     * parse.excludePaths}, the default plain-text masks and a default execution context.
     */
    public final LstBuildResult build(Path projectDir, Set<String> restrictToExtensions) {
        return build(
                projectDir, toolConfig.parse().excludePaths(), List.of(), restrictToExtensions);
    }

    /** {@link #build(Path, List, List, Set, ExecutionContext)} with a default execution context. */
    public final LstBuildResult build(
            Path projectDir,
            List<String> excludePaths,
            List<String> plainTextMasks,
            Set<String> restrictToExtensions) {
        return build(
                projectDir,
                excludePaths,
                plainTextMasks,
                restrictToExtensions,
                new InMemoryExecutionContext(t -> {}));
    }

    /**
     * Parse all source files in {@code projectDir} into OpenRewrite SourceFile trees.
     *
     * <p>Runs the 4-stage classpath resolution pipeline (skipped entirely when no JVM source files
     * survive {@code excludePaths}), then dispatches each collected file to the appropriate
     * language parser based on its extension.
     *
     * @param projectDir Root of the project to parse. Must be an existing directory.
     * @param excludePaths Glob patterns (relative to {@code projectDir}) of files to skip. Same
     *     semantics as the upstream OpenRewrite Gradle/Maven plugin exclusions. Resolved by {@link
     *     io.github.skhokhlov.rewriterunner.RewriteRunner} from CLI override over {@link
     *     io.github.skhokhlov.rewriterunner.config.ParseConfig#excludePaths} before reaching here.
     * @param plainTextMasks Glob patterns (relative to {@code projectDir}) of otherwise-unhandled
     *     files to parse with {@link org.openrewrite.text.PlainTextParser}. Non-empty values
     *     replace the upstream defaults.
     * @param restrictToExtensions When non-empty, only parse files whose extension is in this set.
     *     Use for specialized non-JVM parsers (Docker/HCL/Proto) when Stage 0 succeeded.
     * @param ctx OpenRewrite execution context. Defaults to an {@link
     *     org.openrewrite.InMemoryExecutionContext} that logs parse warnings without aborting.
     * @return An {@link LstBuildResult} containing the parsed source files and execution
     *     diagnostics.
     */
    public final LstBuildResult build(
            Path projectDir,
            List<String> excludePaths,
            List<String> plainTextMasks,
            Set<String> restrictToExtensions,
            ExecutionContext ctx) {
        List<Throwable> pendingErrors = new ArrayList<>();
        ExecutionContext parseCtx =
                new DelegatingExecutionContext(ctx) {
                    private final Consumer<Throwable> errorConsumer =
                            t -> {
                                pendingErrors.add(t);
                                logger.warn("Parse warning: " + t.getMessage());
                                logger.info("Parse warning details:\n" + stackTraceToString(t));
                                super.getOnError().accept(t);
                            };

                    @Override
                    public Consumer<Throwable> getOnError() {
                        return errorConsumer;
                    }
                };
        List<ParseFailure> parseFailures = new ArrayList<>();
        List<String> effectivePlainTextMasks;
        if (!restrictToExtensions.isEmpty()) {
            effectivePlainTextMasks = List.of();
        } else {
            effectivePlainTextMasks = toolConfig.resolvedPlainTextMasks(plainTextMasks);
        }
        Map<ParserRegistration, List<Path>> batches =
                parserRegistry.collect(
                        projectDir,
                        excludePaths,
                        effectivePlainTextMasks,
                        restrictToExtensions,
                        specializedOnly);
        int totalFiles = 0;
        for (List<Path> batchFiles : batches.values()) {
            totalFiles += batchFiles.size();
        }
        logger.lifecycle(
                "Found "
                        + totalFiles
                        + " files to parse across "
                        + batches.size()
                        + " parser group(s)");
        if (totalFiles == 0) {
            return new LstBuildResult(
                    List.of(),
                    new ExecutionDiagnostics(
                            null,
                            0,
                            List.copyOf(parseFailures),
                            0,
                            null,
                            WriteOutcome.EMPTY,
                            List.of()));
        }

        // ── 4-stage classpath resolution ──────────────────────────────────────
        // Skip the four classpath stages entirely when no JVM source survived
        // [excludePaths] filtering — running mvn/gradle subprocesses is pointless when no
        // parser would consume their output.
        Map<ParserRegistration, ParserProvider> providers = new LinkedHashMap<>();
        for (ParserRegistration registration : batches.keySet()) {
            providers.put(registration, parserRegistry.loadProvider(registration));
        }
        boolean hasJvmSources = false;
        for (ParserProvider provider : providers.values()) {
            if (provider.requiresClasspath()) {
                hasJvmSources = true;
                break;
            }
        }
        ClasspathResolutionResult resolutionResult;
        if (hasJvmSources) {
            resolutionResult = resolveClasspath(projectDir, parseFailures);
        } else {
            logger.info("No JVM source files in scope — skipping classpath resolution stages.");
            resolutionResult = new ClasspathResolutionResult(List.of());
        }
        List<Path> classpath = resolutionResult.classpath();

        // ── Shared type cache — all JVM parsers share one instance ────────────
        JavaTypeCache typeCache = new JavaTypeCache();

        // ── Provenance markers — computed once, attached to all source files ──
        @Nullable BuildEnvironment buildEnv = markerFactory.buildEnvironment();
        @Nullable GitProvenance gitProvenance = markerFactory.gitProvenance(projectDir, buildEnv);
        OperatingSystemProvenance osProvenance = markerFactory.operatingSystem();
        @Nullable BuildTool buildToolMarker = markerFactory.detectBuildToolMarker(projectDir);

        // ── Per-file version caches (module dir → (source, target)) ─────────
        Map<Path, VersionDetector.@Nullable VersionPair> javaVersionCache = new LinkedHashMap<>();
        Map<Path, VersionDetector.@Nullable VersionPair> kotlinVersionCache = new LinkedHashMap<>();

        // ── Warn unconditionally when all stages produced empty classpath ─────
        if (classpath.isEmpty() && hasJvmSources) {
            logger.warn(
                    "Classpath resolution failed across all 4 stages — type information will be"
                            + " missing. Recipe results may be incomplete.");
        }

        // ── Gradle DSL classpath (resolved at most once per build() call) ─────
        LazyValue<List<Path>> gradleDslClasspath =
                new LazyValue<>(
                        () -> gradleDslClasspathResolver.resolveGradleDslClasspath(projectDir));

        // ── JavaSourceSet markers — built once per name, shared across files ──
        LazyValue<JavaSourceSet> mainSourceSet =
                new LazyValue<>(() -> JavaSourceSet.build("main", classpath));
        LazyValue<JavaSourceSet> testSourceSet =
                new LazyValue<>(() -> JavaSourceSet.build("test", classpath));

        // ── Parse each language ───────────────────────────────────────────────
        List<SourceFile> allSources = new ArrayList<>();

        ParserContext parserContext =
                new ParserContext(projectDir, classpath, typeCache, logger, gradleDslClasspath);
        for (Map.Entry<ParserRegistration, List<Path>> batch : batches.entrySet()) {
            ParserRegistration registration = batch.getKey();
            List<Path> files = batch.getValue();
            ParserProvider provider = getValue(providers, registration);
            String parserName;
            if (provider instanceof BuiltinParserProviders.Java) {
                parserName = "JavaParser";
            } else if (provider instanceof BuiltinParserProviders.Kotlin
                    || provider instanceof BuiltinParserProviders.KotlinScript) {
                parserName = "KotlinParser";
            } else if (provider instanceof BuiltinParserProviders.Groovy) {
                parserName = "GroovyParser";
            } else if (provider instanceof BuiltinParserProviders.GradleKotlin
                    || provider instanceof BuiltinParserProviders.GradleGroovy) {
                parserName = "GradleParser";
            } else if (provider instanceof BuiltinParserProviders.Maven) {
                parserName = "MavenParser";
            } else if (provider instanceof BuiltinParserProviders.Xml) {
                parserName = "XmlParser";
            } else if (provider instanceof BuiltinParserProviders.Yaml) {
                parserName = "YamlParser";
            } else if (provider instanceof BuiltinParserProviders.Json) {
                parserName = "JsonParser";
            } else if (provider instanceof BuiltinParserProviders.Properties) {
                parserName = "PropertiesParser";
            } else if (provider instanceof BuiltinParserProviders.Toml) {
                parserName = "TomlParser";
            } else if (provider instanceof BuiltinParserProviders.Hcl) {
                parserName = "HclParser";
            } else if (provider instanceof BuiltinParserProviders.Protobuf) {
                parserName = "ProtoParser";
            } else if (provider instanceof BuiltinParserProviders.Docker) {
                parserName = "DockerParser";
            } else if (provider instanceof BuiltinParserProviders.PlainText) {
                parserName = "PlainTextParser";
            } else {
                parserName = registration.id();
            }
            logger.info(
                    "Parsing "
                            + files.size()
                            + " file(s) with "
                            + parserName
                            + " ["
                            + registration.id()
                            + "]");
            List<SourceFile> parsed;
            if (provider instanceof BuiltinParserProviders.Maven) {
                parsed = parsePomFilesWithFallback(files, projectDir, parseCtx, parseFailures);
            } else if (provider instanceof BuiltinParserProviders.GradleKotlin
                    || provider instanceof BuiltinParserProviders.GradleGroovy) {
                boolean kotlin = provider instanceof BuiltinParserProviders.GradleKotlin;
                List<SourceFile> gradleParsed;
                try {
                    GradleParser parser;
                    if (kotlin) {
                        parser =
                                buildGradleKtsParser(
                                        classpath, gradleDslClasspath.get(), typeCache);
                    } else {
                        parser =
                                buildGradleGroovyParser(
                                        classpath, gradleDslClasspath.get(), typeCache);
                    }
                    List<SourceFile> raw;
                    try (Stream<SourceFile> stream = parser.parse(files, projectDir, parseCtx)) {
                        raw = stream.toList();
                    }
                    recordParseFailures(parserName, files, raw, projectDir, parseFailures);
                    gradleParsed = raw;
                } catch (Exception failure) {
                    logger.warn(
                            "GradleParser failed, falling back to "
                                    + (kotlin ? "KotlinParser" : "GroovyParser")
                                    + ": "
                                    + failure.getMessage());
                    recordBatchFailure(parserName, files, projectDir, parseFailures, failure);
                    gradleParsed =
                            parseAndRecord(
                                    kotlin ? "KotlinParser" : "GroovyParser",
                                    files,
                                    projectDir,
                                    parseFailures,
                                    () -> {
                                        // NOTE(java-port): typeCache(...) is deprecated upstream;
                                        // Kotlin compiled this call with a deprecation warning.
                                        @SuppressWarnings("deprecation")
                                        Parser fallback =
                                                kotlin
                                                        ? KotlinParser.builder()
                                                                .classpath(
                                                                        plus(
                                                                                classpath,
                                                                                gradleDslClasspath
                                                                                        .get()))
                                                                .typeCache(typeCache)
                                                                .build()
                                                        : GroovyParser.builder()
                                                                .classpath(
                                                                        plus(
                                                                                classpath,
                                                                                gradleDslClasspath
                                                                                        .get()))
                                                                .typeCache(typeCache)
                                                                .build();
                                        try (Stream<SourceFile> stream =
                                                fallback.parse(files, projectDir, parseCtx)) {
                                            return stream.toList();
                                        }
                                    });
                }
                parsed = gradleParsed;
            } else {
                // Construction errors are execution failures, not dropped-file parse warnings.
                Parser parser;
                try {
                    if (provider instanceof BuiltinParserProviders.Java) {
                        parser = buildJavaParser(classpath, typeCache);
                    } else if (provider instanceof BuiltinParserProviders.Xml) {
                        parser = buildXmlParser();
                    } else {
                        parser = provider.create(parserContext, registration.options());
                    }
                } catch (Exception failure) {
                    throw new IllegalStateException(
                            "Cannot construct parser '"
                                    + registration.id()
                                    + "' "
                                    + "("
                                    + registration.providerClassName()
                                    + "): "
                                    + failure.getMessage(),
                            failure);
                }
                parsed =
                        parseAndRecord(
                                parserName,
                                files,
                                projectDir,
                                parseFailures,
                                () -> {
                                    try (Stream<SourceFile> stream =
                                            parser.parse(files, projectDir, parseCtx)) {
                                        return stream.toList();
                                    }
                                });
            }
            pendingErrors.clear();
            for (SourceFile sourceFile : parsed) {
                Path absPath = projectDir.resolve(sourceFile.getSourcePath());
                SourceFile enriched;
                if (provider instanceof BuiltinParserProviders.Java) {
                    VersionDetector.VersionPair versions =
                            versionDetector.detectJavaVersionForFile(
                                    absPath, projectDir, javaVersionCache);
                    String source = versions.source();
                    String target = versions.target();
                    JavaSourceSet sourceSet =
                            isTestPath(absPath) ? testSourceSet.get() : mainSourceSet.get();
                    enriched =
                            sourceFile.withMarkers(
                                    sourceFile
                                            .getMarkers()
                                            .add(
                                                    versionDetector.buildJavaVersionMarker(
                                                            source, target))
                                            .addIfAbsent(sourceSet));
                } else if (provider instanceof BuiltinParserProviders.Kotlin
                        || provider instanceof BuiltinParserProviders.KotlinScript) {
                    VersionDetector.VersionPair versions =
                            versionDetector.detectKotlinVersionForFile(
                                    absPath, projectDir, kotlinVersionCache);
                    String source = versions.source();
                    String target = versions.target();
                    Markers markers =
                            sourceFile
                                    .getMarkers()
                                    .add(versionDetector.buildJavaVersionMarker(source, target));
                    if (provider instanceof BuiltinParserProviders.Kotlin) {
                        markers =
                                markers.addIfAbsent(
                                        isTestPath(absPath)
                                                ? testSourceSet.get()
                                                : mainSourceSet.get());
                    }
                    enriched = sourceFile.withMarkers(markers);
                } else if (provider instanceof BuiltinParserProviders.Groovy) {
                    enriched =
                            sourceFile.withMarkers(
                                    sourceFile
                                            .getMarkers()
                                            .addIfAbsent(
                                                    isTestPath(absPath)
                                                            ? testSourceSet.get()
                                                            : mainSourceSet.get()));
                } else if (provider instanceof BuiltinParserProviders.GradleKotlin
                        || provider instanceof BuiltinParserProviders.GradleGroovy) {
                    enriched =
                            markerFactory.addGradleProjectMarker(
                                    sourceFile, projectDir, resolutionResult);
                } else {
                    enriched = sourceFile;
                }
                allSources.add(enriched);
            }
        }

        logger.info("LST build complete: " + allSources.size() + " SourceFile(s)");

        // ── Attach provenance markers to every source file ────────────────────
        List<SourceFile> withMarkers = new ArrayList<>(allSources.size());
        for (SourceFile sf : allSources) {
            Markers markers = sf.getMarkers();
            if (buildEnv != null) {
                markers = markers.addIfAbsent(buildEnv);
            }
            if (gitProvenance != null) {
                markers = markers.addIfAbsent(gitProvenance);
            }
            markers = markers.addIfAbsent(osProvenance);
            if (buildToolMarker != null) {
                markers = markers.addIfAbsent(buildToolMarker);
            }
            if (markers == sf.getMarkers()) {
                withMarkers.add(sf);
            } else {
                SourceFile marked = sf.withMarkers(markers);
                withMarkers.add(marked);
            }
        }

        int resolvedJarCount = 0;
        for (Path entry : classpath) {
            if (entry.toString().endsWith(".jar")) {
                resolvedJarCount++;
            }
        }
        int parsedFileCount = 0;
        for (SourceFile sf : withMarkers) {
            if (!(sf instanceof ParseError)) {
                parsedFileCount++;
            }
        }
        ExecutionDiagnostics diagnostics =
                new ExecutionDiagnostics(
                        resolutionResult.stageUsed(),
                        resolvedJarCount,
                        List.copyOf(parseFailures),
                        parsedFileCount,
                        null,
                        WriteOutcome.EMPTY,
                        List.of());
        return new LstBuildResult(withMarkers, diagnostics);
    }

    /**
     * Parse {@code pom.xml} files with {@link MavenParser}, falling back to {@link XmlParser} when
     * {@link MavenParser} throws an {@code IllegalArgumentException} whose cause is a {@link
     * java.net.URISyntaxException} (the failure mode {@code MavenPomDownloader} produces via {@code
     * URI.create(...)} when a coordinate or repository URL contains an illegal URI character).
     *
     * <p>Strategy:
     *
     * <ol>
     *   <li>Try the batch with {@link MavenParser} — all poms together so parent/module
     *       relationships resolve normally.
     *   <li>On URI failure, retry each pom individually so a single bad pom does not poison its
     *       siblings.
     *   <li>Any pom that still trips {@link MavenParser} is reparsed with {@link XmlParser} so the
     *       file still shows up in the LST (without {@code MavenResolutionResult} markers) and
     *       recorded in {@code failures}.
     * </ol>
     *
     * <p>Exceptions without a {@link java.net.URISyntaxException} in their cause chain are rethrown
     * — the fallback is intentionally narrow so unrelated MavenParser regressions surface rather
     * than being silently downgraded to XmlParser.
     */
    private List<SourceFile> parsePomFilesWithFallback(
            List<Path> pomFiles,
            Path projectDir,
            ExecutionContext parseCtx,
            List<ParseFailure> failures) {
        try {
            List<SourceFile> parsed =
                    buildMavenParser().parse(pomFiles, projectDir, parseCtx).toList();
            // Scan the batch output for ParseError SourceFiles and silently dropped poms —
            // MavenParser may signal per-file trouble without throwing.
            recordParseFailures("MavenParser", pomFiles, parsed, projectDir, failures);
            return parsed;
        } catch (Throwable e) {
            if (!isUriFailure(e)) {
                throw e;
            }
            logger.warn(
                    "MavenParser failed on the pom batch ("
                            + e.getMessage()
                            + "); "
                            + "retrying each pom.xml individually");
            List<SourceFile> result = new ArrayList<>();
            for (Path pom : pomFiles) {
                try {
                    List<SourceFile> parsedOne =
                            buildMavenParser().parse(List.of(pom), projectDir, parseCtx).toList();
                    // Per-pom retry can still produce ParseError / drops without throwing.
                    recordParseFailures(
                            "MavenParser", List.of(pom), parsedOne, projectDir, failures);
                    result.addAll(parsedOne);
                } catch (Throwable single) {
                    if (!isUriFailure(single)) {
                        throw single;
                    }
                    String rel = projectDir.relativize(pom).normalize().toString();
                    logger.warn(
                            "Failed to parse "
                                    + rel
                                    + " with MavenParser ("
                                    + single.getMessage()
                                    + "); "
                                    + "falling back to XmlParser");
                    String singleMessage = single.getMessage();
                    failures.add(
                            new ParseFailure(
                                    rel,
                                    singleMessage != null
                                            ? singleMessage
                                            : single.getClass().getSimpleName(),
                                    "MavenParser"));
                    result.addAll(
                            parseAndRecord(
                                    "XmlParser",
                                    List.of(pom),
                                    projectDir,
                                    failures,
                                    () ->
                                            buildXmlParser()
                                                    .parse(List.of(pom), projectDir, parseCtx)
                                                    .toList()));
                }
            }
            return result;
        }
    }

    /**
     * True when {@code t} or any cause in its chain is a {@link java.net.URISyntaxException}.
     *
     * <p>{@code MavenPomDownloader} calls {@code URI.create(...)}, which wraps {@code
     * URISyntaxException} inside {@code IllegalArgumentException}. Matching on the {@code
     * URISyntaxException} cause (rather than any {@code IllegalArgumentException}) keeps the
     * fallback narrow so unrelated MavenParser bugs surface instead of being silently downgraded.
     */
    private boolean isUriFailure(Throwable t) {
        for (Throwable current = t; current != null; current = current.getCause()) {
            if (current instanceof java.net.URISyntaxException) {
                return true;
            }
        }
        return false;
    }

    // ─── Overrideable parser factories (for testing fallback paths) ──────────

    /** Creates the {@link JavaParser} used for {@code .java} files. Overrideable in tests. */
    // NOTE(java-port): typeCache(...) is deprecated upstream; Kotlin compiled this call with a
    // deprecation warning.
    @SuppressWarnings("deprecation")
    protected Parser buildJavaParser(List<Path> classpath, JavaTypeCache typeCache) {
        return JavaParser.fromJavaVersion().classpath(classpath).typeCache(typeCache).build();
    }

    /**
     * Creates the {@link XmlParser} used for non-pom {@code .xml} files and the pom fallback.
     * Overrideable in tests.
     */
    protected Parser buildXmlParser() {
        return new XmlParser();
    }

    /**
     * Creates the {@link GradleParser} used for {@code .gradle.kts} files. Overrideable in tests.
     */
    // NOTE(java-port): typeCache(...) is deprecated upstream; Kotlin compiled this call with a
    // deprecation warning.
    @SuppressWarnings("deprecation")
    protected GradleParser buildGradleKtsParser(
            List<Path> classpath, List<Path> gradleDslClasspath, JavaTypeCache typeCache) {
        return GradleParser.builder()
                .kotlinParser(
                        KotlinParser.builder()
                                .classpath(plus(classpath, gradleDslClasspath))
                                .typeCache(typeCache))
                .buildscriptClasspath(gradleDslClasspath)
                .build();
    }

    /**
     * Creates the {@link GradleParser} used for {@code .gradle} (Groovy DSL) files. Overrideable in
     * tests.
     */
    // NOTE(java-port): typeCache(...) is deprecated upstream; Kotlin compiled this call with a
    // deprecation warning.
    @SuppressWarnings("deprecation")
    protected GradleParser buildGradleGroovyParser(
            List<Path> classpath, List<Path> gradleDslClasspath, JavaTypeCache typeCache) {
        return GradleParser.builder()
                .groovyParser(
                        GroovyParser.builder()
                                .classpath(plus(classpath, gradleDslClasspath))
                                .typeCache(typeCache))
                .buildscriptClasspath(gradleDslClasspath)
                .build();
    }

    /** Creates Stage 4 through the injected factory. Retained for subclass compatibility. */
    protected LocalRepositoryStage createLocalRepositoryStage(Path projectDir) {
        return localRepositoryStageFactory.apply(projectDir);
    }

    /** Creates the {@link MavenParser} used for {@code pom.xml} files. Overrideable in tests. */
    protected MavenParser buildMavenParser() {
        return MavenParser.builder().build();
    }

    // ─── Classpath resolution (4 stages) ─────────────────────────────────────

    /**
     * Directories where the project's own compiled classes might live, including subprojects. Added
     * to the classpath so that intra-project type references resolve correctly.
     *
     * <p>Scans {@code projectDir} recursively up to depth 10, pruning hidden subtrees (e.g. {@code
     * .git}), so compiled output from nested Gradle subprojects (e.g. {@code
     * core/build/classes/kotlin/main}) and Maven submodules (e.g. {@code module-a/target/classes})
     * is included.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public final List<Path> projectClassDirs(Path projectDir) {
        return ProjectClassDirs.projectClassDirs(projectDir);
    }

    private ClasspathResolutionResult resolveClasspath(
            Path projectDir, List<ParseFailure> parseFailures) {
        @Nullable ClasspathResolutionResult firstResolved = null;
        for (ClasspathStage stage : classpathStages) {
            firstResolved = stage.resolve(projectDir, parseFailures);
            if (firstResolved != null) {
                break;
            }
        }
        ClasspathResolutionResult resolved =
                firstResolved != null ? firstResolved : new ClasspathResolutionResult(List.of());
        List<Path> classDirs = projectClassDirs(projectDir);
        if (!classDirs.isEmpty()) {
            logger.info("Appending " + classDirs.size() + " project class dir(s) to classpath");
        }
        return resolved.withClasspath(plus(resolved.classpath(), classDirs));
    }

    private final class LocalRepositoryClasspathStage implements ClasspathStage {
        @Override
        public @Nullable ClasspathResolutionResult resolve(
                Path projectDir, List<ParseFailure> parseFailures) {
            logger.info("Stage 4: scanning local Maven/Gradle caches");
            LocalRepositoryStage localRepositoryStage = createLocalRepositoryStage(projectDir);
            List<String> declaredCoords = gatherDeclaredCoordinates(projectDir);
            List<Path> jars = localRepositoryStage.findAvailableJars(declaredCoords);
            if (jars.isEmpty()) {
                logger.warn("Stage 4 (local cache): no cached JARs found");
                return null;
            }
            logger.info("Stage 4: using " + jars.size() + " locally cached JAR(s)");
            return new ClasspathResolutionResult(jars, null, UsedExecutionStage.LOCAL_REPOSITORY);
        }
    }

    /**
     * Extract declared dependency coordinates using the same static descriptor discovery as Stage
     * 3, without triggering Maven Resolver downloads. Returns {@code groupId:artifactId:version}
     * strings suitable for {@link LocalRepositoryStage#findAvailableJars}.
     *
     * <p>Internal API: not part of the supported library surface.
     */
    public final List<String> gatherDeclaredCoordinates(Path projectDir) {
        try {
            return buildFileParseStage.gatherAllCoordinates(projectDir);
        } catch (Exception ignored) {
            return List.of();
        }
    }

    // ─── Source set inference ─────────────────────────────────────────────────

    private boolean isTestPath(Path absPath) {
        return absPath.toString().contains(File.separatorChar + "test" + File.separatorChar);
    }

    // ─── Parse-failure collection (shared across every parser site) ──────────

    /**
     * Run {@code parse} for {@code parserName} and record any failures it produces into {@code
     * failures}:
     *
     * <ul>
     *   <li><b>Thrown exceptions</b> — caught here so the LST build never aborts on a single broken
     *       parser. One {@link ParseFailure} is recorded for every file in {@code inputFiles}, each
     *       carrying the exception message; the function returns an empty list.
     *   <li><b>{@link ParseError} SourceFiles</b> — OpenRewrite parsers signal per-file failure by
     *       returning a {@link ParseError} in their output. The error stays in the returned list so
     *       callers can still see (and inspect) it, but a {@link ParseFailure} is recorded pointing
     *       at the same path.
     *   <li><b>Silently dropped files</b> — any {@code inputFiles} entry that does not appear in
     *       the parser output is recorded as a {@link ParseFailure} with a {@code silently dropped}
     *       reason.
     * </ul>
     */
    private List<SourceFile> parseAndRecord(
            String parserName,
            List<Path> inputFiles,
            Path projectDir,
            List<ParseFailure> failures,
            Supplier<List<SourceFile>> parse) {
        // Catch [Exception] only — fatal [Error]s (OOM, StackOverflow, …) signal an
        // invalid JVM state and must propagate so the run fails fast rather than
        // emitting misleading partial results.
        List<SourceFile> parsed;
        try {
            parsed = parse.get();
        } catch (Exception e) {
            recordBatchFailure(parserName, inputFiles, projectDir, failures, e);
            return List.of();
        }
        recordParseFailures(parserName, inputFiles, parsed, projectDir, failures);
        return parsed;
    }

    /**
     * Inspect a successful parser run for {@link ParseError} SourceFiles and silently dropped input
     * files. Records a {@link ParseFailure} for each. Used directly by the Gradle DSL paths so they
     * can still trigger their Kotlin/Groovy fallback when the parser itself throws.
     */
    private void recordParseFailures(
            String parserName,
            List<Path> inputFiles,
            List<SourceFile> parsedFiles,
            Path projectDir,
            List<ParseFailure> failures) {
        for (SourceFile parsedFile : parsedFiles) {
            if (!(parsedFile instanceof ParseError pe)) {
                continue;
            }
            String message =
                    pe.getMarkers()
                            .findFirst(ParseExceptionResult.class)
                            .map(it -> {
                                String m = it.getMessage();
                                return !m.isBlank() ? m : it.getExceptionType();
                            })
                            .orElse("parse error");
            String rel = pe.getSourcePath().normalize().toString();
            failures.add(new ParseFailure(rel, message, parserName));
            logger.warn(parserName + " produced a ParseError for " + rel + ": " + message);
        }

        Set<Path> parsedPaths = new LinkedHashSet<>();
        for (SourceFile parsedFile : parsedFiles) {
            parsedPaths.add(parsedFile.getSourcePath().normalize());
        }
        for (Path file : inputFiles) {
            Path rel = projectDir.relativize(file).normalize();
            if (!parsedPaths.contains(rel)) {
                failures.add(
                        new ParseFailure(
                                rel.toString(), "silently dropped by " + parserName, parserName));
                logger.warn(parserName + " silently dropped " + rel);
            }
        }
    }

    /**
     * Record one {@link ParseFailure} per file when an entire parser invocation throws. Used
     * directly by the Gradle DSL paths before they trigger their Kotlin/Groovy fallback.
     */
    private void recordBatchFailure(
            String parserName,
            List<Path> inputFiles,
            Path projectDir,
            List<ParseFailure> failures,
            Throwable cause) {
        String causeMessage = cause.getMessage();
        String reason =
                causeMessage != null && !causeMessage.isBlank()
                        ? causeMessage
                        : cause.getClass().getSimpleName();
        logger.warn(
                parserName + " threw on a batch of " + inputFiles.size() + " file(s): " + reason);
        logger.info(parserName + " failure details:\n" + stackTraceToString(cause));
        for (Path file : inputFiles) {
            String rel = projectDir.relativize(file).normalize().toString();
            failures.add(new ParseFailure(rel, reason, parserName));
        }
    }

    // NOTE(java-port): Kotlin `Throwable.stackTraceToString()`.
    private static String stackTraceToString(Throwable throwable) {
        StringWriter sw = new StringWriter();
        PrintWriter pw = new PrintWriter(sw);
        throwable.printStackTrace(pw);
        pw.flush();
        return sw.toString();
    }

    // NOTE(java-port): Kotlin `List<Path> + List<Path>`.
    private static List<Path> plus(List<Path> first, List<Path> second) {
        List<Path> combined = new ArrayList<>(first.size() + second.size());
        combined.addAll(first);
        combined.addAll(second);
        return combined;
    }

    // NOTE(java-port): Kotlin `map.getValue(key)`.
    private static <K, V> V getValue(Map<K, V> map, K key) {
        V value = map.get(key);
        if (value == null) {
            throw new NoSuchElementException("Key " + key + " is missing in the map.");
        }
        return value;
    }

    /**
     * NOTE(java-port): the local {@code val x by lazy { ... }} delegates of {@code build()}.
     * Kotlin's default lazy is synchronized and retries the initializer after a failure; this
     * holder does the same.
     */
    private static final class LazyValue<T> implements Supplier<T> {
        private final Supplier<T> initializer;
        private @Nullable T value;

        LazyValue(Supplier<T> initializer) {
            this.initializer = initializer;
        }

        @Override
        public synchronized T get() {
            T current = value;
            if (current == null) {
                current = initializer.get();
                value = current;
            }
            return current;
        }
    }
}
