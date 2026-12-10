package io.github.skhokhlov.rewriterunner.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;

import io.github.skhokhlov.rewriterunner.AetherContext;
import io.github.skhokhlov.rewriterunner.RewriteRunner;
import io.github.skhokhlov.rewriterunner.RunResult;
import io.github.skhokhlov.rewriterunner.RunnerLogger;
import io.github.skhokhlov.rewriterunner.Unchecked;
import io.github.skhokhlov.rewriterunner.UsedExecutionStage;
import io.github.skhokhlov.rewriterunner.config.RepositoryConfig;

import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.resolution.ArtifactRequest;
import org.eclipse.aether.resolution.ArtifactResult;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

/** Real Maven acceptance fixture for repository forwarding, settings preservation and failure. */
final class MavenRepositoryScenario {
    private static final String EXECUTOR_PROBE_CLASS =
            "io.github.skhokhlov.rewriterunner.integration.probe.ExecutorProbeRecipe";

    private MavenRepositoryScenario() {}

    static void runMavenRepositoryScenario() {
        try {
            runScenario();
        } catch (Exception e) {
            throw Unchecked.rethrow(e);
        }
    }

    private static void runScenario() throws Exception {
        PluginRealExecutionIntegrationTest.requireMavenCentralReachable();
        Path project = Files.createTempDirectory("maven-repositories-");
        Path repository = project.resolve("private-repository");
        Files.createDirectories(repository);
        String group = "com.example.repository" + UUID.randomUUID().toString().replace("-", "");
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        List<String> logs = Collections.synchronizedList(new ArrayList<>());
        RunnerLogger logger =
                new RunnerLogger() {
                    @Override
                    public void lifecycle(String message) {
                        logs.add(message);
                    }

                    @Override
                    public void info(String message) {
                        logs.add(message);
                    }

                    @Override
                    public void debug(String message) {
                        logs.add(message);
                    }

                    @Override
                    public void warn(String message) {
                        logs.add(message);
                    }

                    @Override
                    public void error(String message, @Nullable Throwable cause) {
                        logs.add(message);
                    }
                };
        String credentials = "repo-user:repo-password";
        String authorization =
                "Basic "
                        + Base64.getEncoder()
                                .encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/",
                exchange -> {
                    if (!Objects.equals(
                            exchange.getRequestHeaders().getFirst("Authorization"),
                            authorization)) {
                        exchange.getResponseHeaders()
                                .add("WWW-Authenticate", "Basic realm=repository");
                        exchange.sendResponseHeaders(401, -1);
                    } else {
                        requests.add(exchange.getRequestURI().getPath());
                        String requestPath = exchange.getRequestURI().getPath();
                        Path file =
                                repository.resolve(
                                        requestPath.startsWith("/")
                                                ? requestPath.substring(1)
                                                : requestPath);
                        if (Files.isRegularFile(file)) {
                            byte[] bytes = Files.readAllBytes(file);
                            exchange.sendResponseHeaders(200, bytes.length);
                            exchange.getResponseBody().write(bytes);
                        } else {
                            exchange.sendResponseHeaders(404, -1);
                        }
                    }
                    exchange.close();
                });
        server.start();
        try {
            publish(repository, group, "private-recipe", "1.0", EXECUTOR_PROBE_CLASS, false);
            publish(
                    repository,
                    group,
                    "private-recipe",
                    "2.0-SNAPSHOT",
                    EXECUTOR_PROBE_CLASS,
                    false);
            Path snapshotDirectory =
                    repository.resolve(group.replace('.', '/') + "/private-recipe/2.0-SNAPSHOT");
            for (String extension : List.of("jar", "pom")) {
                Files.move(
                        snapshotDirectory.resolve("private-recipe-2.0-SNAPSHOT." + extension),
                        snapshotDirectory.resolve(
                                "private-recipe-2.0-20261003.000000-1." + extension));
            }
            Files.writeString(
                    snapshotDirectory.resolve("maven-metadata.xml"),
                    """
                    <metadata><groupId>%1$s</groupId><artifactId>private-recipe</artifactId><version>2.0-SNAPSHOT</version>
                    <versioning><snapshot><timestamp>20261003.000000</timestamp><buildNumber>1</buildNumber></snapshot>
                    <lastUpdated>20261003000000</lastUpdated><snapshotVersions>
                    <snapshotVersion><extension>jar</extension><value>2.0-20261003.000000-1</value><updated>20261003000000</updated></snapshotVersion>
                    <snapshotVersion><extension>pom</extension><value>2.0-20261003.000000-1</value><updated>20261003000000</updated></snapshotVersion>
                    </snapshotVersions></versioning></metadata>\
                    """
                            .formatted(group));
            publish(repository, group, "private-dependency", "1.0", null, false);
            publish(
                    repository,
                    group,
                    "private-plugin",
                    "1.0",
                    "io.github.skhokhlov.rewriterunner.integration.probe.RepositoryProbeMojo",
                    true);
            try (Stream<Path> paths = Files.walk(repository)) {
                for (Path file : paths.filter(Files::isRegularFile).toList()) {
                    byte[] digest =
                            MessageDigest.getInstance("SHA-1").digest(Files.readAllBytes(file));
                    Files.writeString(
                            file.resolveSibling(file.getFileName() + ".sha1"),
                            HexFormat.of().formatHex(digest));
                }
            }
            PluginScenarios.MAVEN_SINGLE_FILE.setUpProject().accept(project);
            Path pom = project.resolve("pom.xml");
            Files.writeString(
                    pom,
                    BaseIntegrationTest.readText(pom)
                            .replace(
                                    "</project>",
                                    """
                                    <dependencies><dependency><groupId>%1$s</groupId><artifactId>private-dependency</artifactId><version>1.0</version></dependency></dependencies>
                                    <build><plugins><plugin><groupId>%1$s</groupId><artifactId>private-plugin</artifactId><version>1.0</version>
                                    <executions><execution><phase>validate</phase><goals><goal>probe</goal></goals></execution></executions>
                                    </plugin></plugins></build></project>\
                                    """
                                            .formatted(group)));
            Path userSettings = project.resolve("user-settings.xml");
            Path globalSettings = project.resolve("global-settings.xml");
            // The mirror proves runner sources pass through Maven's own mirror selector. Its
            // credentials come from user settings; a separate global profile must remain active.
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            String mirrorSettings =
                    """
                    <settings><mirrors><mirror><id>private-mirror</id><mirrorOf>*,!central</mirrorOf><url>%1$s</url></mirror></mirrors>
                    <servers><server><id>private-mirror</id><username>repo-user</username><password>repo-password</password></server></servers></settings>\
                    """
                            .formatted(url);
            Files.writeString(userSettings, mirrorSettings);
            Files.writeString(
                    globalSettings,
                    """
                    <settings><profiles><profile><id>global</id><properties><global.setting.preserved>1.0</global.setting.preserved></properties></profile></profiles>
                    <activeProfiles><activeProfile>global</activeProfile></activeProfiles></settings>\
                    """);
            PluginRealExecutionIntegrationTest.installRealWrapper(project);
            Path wrapper = project.resolve("mvnw");
            Files.writeString(
                    wrapper,
                    BaseIntegrationTest.readText(wrapper)
                            .replace(
                                    "\"$@\"",
                                    "-s \""
                                            + userSettings
                                            + "\" -gs \""
                                            + globalSettings
                                            + "\" \"$@\""));
            Path source = project.resolve("src/main/java/App.java");
            String original = BaseIntegrationTest.readText(source);
            String originalRecipe = BaseIntegrationTest.readText(project.resolve("rewrite.yaml"));
            for (String version : List.of("1.0", "2.0-SNAPSHOT")) {
                Files.writeString(source, original);
                Files.writeString(project.resolve("rewrite.yaml"), originalRecipe);
                String configuredUrl =
                        version.equals("1.0") ? url : "https://invalid.example/repository";
                if (version.equals("1.0")) {
                    Files.writeString(userSettings, "<settings/>");
                } else {
                    Files.writeString(userSettings, mirrorSettings);
                }
                RewriteRunner.Builder builder =
                        RewriteRunner.builder()
                                .projectDir(project)
                                .activeRecipe(PluginScenarios.MAVEN_SINGLE_FILE.activeRecipe())
                                .recipeArtifact(group + ":private-recipe:" + version)
                                .artifactRepository(
                                        new RepositoryConfig(
                                                configuredUrl, "repo-user", "repo-password"))
                                .logger(logger)
                                .includeMavenCentral(false)
                                .cacheDir(project.resolve("runner-cache"))
                                .executorJvmArgs(List.of("-Xmx512m"))
                                .rewriteConfig(project.resolve("rewrite.yaml"));
                RunResult preview = builder.dryRun(true).build().run();
                assertEquals(
                        UsedExecutionStage.PLUGIN,
                        preview.executionDiagnostics().stageUsed(),
                        String.join("\n", logs));
                assertTrue(!preview.rawDiffs().isEmpty());
                assertEquals(original, BaseIntegrationTest.readText(source));
                RunResult result = builder.dryRun(false).build().run();
                assertEquals(
                        UsedExecutionStage.PLUGIN,
                        result.executionDiagnostics().stageUsed(),
                        String.join("\n", logs));
                assertTrue(
                        !BaseIntegrationTest.readText(source).equals(original),
                        "Apply left source unchanged: " + String.join("\n", logs));
            }
            assertTrue(
                    logs.stream()
                            .noneMatch(
                                    it -> it.contains("repo-user") || it.contains("repo-password")),
                    "Runner logs leaked credentials");
            assertTrue(
                    Files.exists(project.resolve("repository-plugin-ran")),
                    "Custom plugin did not execute: " + String.join("\n", logs));
            for (String artifact :
                    List.of(
                            "private-recipe/1.0/",
                            "private-recipe/2.0-SNAPSHOT/",
                            "private-plugin/1.0/",
                            "private-dependency/1.0/")) {
                assertTrue(
                        requests.stream()
                                .anyMatch(it -> it.contains(artifact) && it.endsWith(".jar")),
                        "Maven did not download " + artifact);
            }
            // A second invocation must recognize the first invocation's cached releases. The
            // random profile may change, but Maven's _remote.repositories source IDs must not.
            String onlineWrapper = BaseIntegrationTest.readText(wrapper);
            Files.writeString(wrapper, onlineWrapper.replace("\"$@\"", "--offline \"$@\""));
            Files.writeString(userSettings, "<settings/>");
            Files.writeString(source, original);
            Files.writeString(project.resolve("rewrite.yaml"), originalRecipe);
            int requestsBeforeOffline = requests.size();
            RunResult cached =
                    RewriteRunner.builder()
                            .projectDir(project)
                            .activeRecipe(PluginScenarios.MAVEN_SINGLE_FILE.activeRecipe())
                            .recipeArtifact(group + ":private-recipe:1.0")
                            .artifactRepository(
                                    new RepositoryConfig(url, "repo-user", "repo-password"))
                            .includeMavenCentral(false)
                            .executorJvmArgs(List.of("-Xmx512m"))
                            .logger(logger)
                            .dryRun(true)
                            .rewriteConfig(project.resolve("rewrite.yaml"))
                            .build()
                            .run();
            assertEquals(
                    UsedExecutionStage.PLUGIN,
                    cached.executionDiagnostics().stageUsed(),
                    String.join("\n", logs));
            assertTrue(!cached.rawDiffs().isEmpty());
            assertEquals(original, BaseIntegrationTest.readText(source));
            assertEquals(
                    requestsBeforeOffline,
                    requests.size(),
                    "Cached releases caused another repository request");
            // The LST/recipe resolver must recognize Maven's source attribution in a shared cache.
            AetherContext runnerResolver =
                    AetherContext.build(
                            Path.of(System.getProperty("user.home"), ".m2", "repository"),
                            List.of(new RepositoryConfig(url, "repo-user", "repo-password")),
                            io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults
                                    .ARTIFACT_RESOLVER_CONNECT_TIMEOUT,
                            io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults
                                    .ARTIFACT_RESOLVER_REQUEST_TIMEOUT,
                            io.github.skhokhlov.rewriterunner.config.ToolConfigDefaults
                                    .ARTIFACT_DOWNLOAD_THREADS,
                            List.of(),
                            false,
                            logger);
            for (String artifact : List.of("private-recipe", "private-dependency")) {
                ArtifactResult resolved =
                        runnerResolver
                                .getSystem()
                                .resolveArtifact(
                                        runnerResolver.getSession(),
                                        new ArtifactRequest(
                                                new DefaultArtifact(
                                                        group + ":" + artifact + ":1.0"),
                                                runnerResolver.getRemoteRepos(),
                                                null));
                assertTrue(resolved.getArtifact().getPath().toFile().isFile());
            }
            assertEquals(
                    requestsBeforeOffline,
                    requests.size(),
                    "Runner re-downloaded Maven-cached artifacts");
            Files.writeString(wrapper, onlineWrapper);
            // Maven swallows EventSpy exceptions. Verify the lifecycle guard aborts before
            // any build goal when repository transport cannot be read, including on apply.
            Path extension = project.resolve("guard-test-extension.jar");
            try (InputStream input =
                            Objects.requireNonNull(
                                    Thread.currentThread()
                                            .getContextClassLoader()
                                            .getResourceAsStream(
                                                    "maven-repositories-extension.jar"));
                    OutputStream output = Files.newOutputStream(extension)) {
                input.transferTo(output);
            }
            Path invalidConfig = project.resolve("invalid-repositories.properties");
            Files.writeString(invalidConfig, "prefix=guard-test\ncount=invalid\n");
            Files.deleteIfExists(project.resolve("repositories-ready"));
            Files.deleteIfExists(project.resolve("repository-plugin-ran"));
            Process process =
                    new ProcessBuilder(
                                    wrapper.toString(),
                                    "-Dmaven.ext.class.path=" + extension,
                                    "-Drewrite.runner.repositories=" + invalidConfig,
                                    "validate")
                            .directory(project.toFile())
                            .redirectErrorStream(true)
                            .start();
            String output;
            try (InputStream stream = process.getInputStream()) {
                output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
            assertTrue(process.waitFor() != 0, "Maven accepted broken repository transport");
            assertTrue(output.contains("Maven repository integration did not initialize"), output);
            assertFalse(Files.exists(project.resolve("repository-plugin-ran")));
        } finally {
            server.stop(0);
            BaseIntegrationTest.deleteRecursively(project);
        }
    }

    private static void publish(
            Path repository,
            String group,
            String artifact,
            String version,
            @Nullable String className,
            boolean plugin)
            throws IOException {
        Path directory =
                repository.resolve(group.replace('.', '/') + "/" + artifact + "/" + version);
        Files.createDirectories(directory);
        try (JarOutputStream jar =
                new JarOutputStream(
                        Files.newOutputStream(
                                directory.resolve(artifact + "-" + version + ".jar")))) {
            if (className != null) {
                String resource = className.replace('.', '/') + ".class";
                jar.putNextEntry(new JarEntry(resource));
                try (InputStream input =
                        Objects.requireNonNull(
                                Thread.currentThread()
                                        .getContextClassLoader()
                                        .getResourceAsStream(resource))) {
                    input.transferTo(jar);
                }
                jar.closeEntry();
            }
            if (plugin) {
                jar.putNextEntry(new JarEntry("META-INF/maven/plugin.xml"));
                jar.write(
                        """
                        <plugin><name>Repository probe</name><groupId>%1$s</groupId>
                        <artifactId>%2$s</artifactId><version>%3$s</version><goalPrefix>repository-probe</goalPrefix>
                        <mojos><mojo><goal>probe</goal><implementation>%4$s</implementation>
                        <language>java</language><instantiationStrategy>per-lookup</instantiationStrategy>
                        <requiresProject>true</requiresProject><threadSafe>true</threadSafe>
                        <parameters><parameter><name>basedir</name><type>java.io.File</type><required>true</required></parameter>
                        <parameter><name>globalSetting</name><type>java.lang.String</type><required>true</required></parameter></parameters>
                        <configuration><basedir implementation="java.io.File" default-value="${project.basedir}"/>
                        <globalSetting implementation="java.lang.String" default-value="${global.setting.preserved}"/></configuration></mojo></mojos></plugin>\
                        """
                                .formatted(group, artifact, version, className)
                                .getBytes(StandardCharsets.UTF_8));
                jar.closeEntry();
            }
        }
        Files.writeString(
                directory.resolve(artifact + "-" + version + ".pom"),
                """
                <project><modelVersion>4.0.0</modelVersion><groupId>%1$s</groupId>
                <artifactId>%2$s</artifactId><version>%3$s</version></project>\
                """
                        .formatted(group, artifact, version));
    }
}
