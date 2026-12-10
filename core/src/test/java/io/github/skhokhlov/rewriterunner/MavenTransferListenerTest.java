package io.github.skhokhlov.rewriterunner;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.metadata.DefaultMetadata;
import org.eclipse.aether.metadata.Metadata;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.transfer.ArtifactNotFoundException;
import org.eclipse.aether.transfer.MetadataNotFoundException;
import org.eclipse.aether.transfer.TransferEvent;
import org.eclipse.aether.transfer.TransferResource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

class MavenTransferListenerTest {

    /** Simple {@link RunnerLogger} that records calls for assertion in tests. */
    private static final class CapturingLogger implements RunnerLogger {
        record LogEntry(String level, String message) {}

        final List<LogEntry> entries = new ArrayList<>();

        @Override
        public void lifecycle(String message) {
            entries.add(new LogEntry("INFO", message));
        }

        @Override
        public void info(String message) {
            entries.add(new LogEntry("INFO", message));
        }

        @Override
        public void debug(String message) {
            entries.add(new LogEntry("DEBUG", message));
        }

        @Override
        public void warn(String message) {
            entries.add(new LogEntry("WARN", message));
        }

        @Override
        public void error(String message, @Nullable Throwable cause) {
            entries.add(new LogEntry("ERROR", message));
        }

        List<String> messages() {
            return entries.stream().map(LogEntry::message).toList();
        }

        List<String> levels() {
            return entries.stream().map(LogEntry::level).toList();
        }
    }

    private static RepositorySystemSession session() throws Exception {
        return new RepositorySystemSupplier()
                .get()
                .createSessionBuilder()
                .withLocalRepositories(
                        new LocalRepository(Files.createTempDirectory("aether-test-")))
                .build();
    }

    private static TransferResource resource() {
        return resource("central", "https://repo.maven.apache.org/maven2/", 0L);
    }

    private static TransferResource resource(long contentLength) {
        return resource("central", "https://repo.maven.apache.org/maven2/", contentLength);
    }

    private static TransferResource resource(String repoId, String repoUrl) {
        return resource(repoId, repoUrl, 0L);
    }

    private static TransferResource resource(String repoId, String repoUrl, long contentLength) {
        return resource(
                repoId,
                repoUrl,
                "org/openrewrite/rewrite-core/8.75.3/rewrite-core-8.75.3.jar",
                contentLength);
    }

    private static TransferResource resource(
            String repoId, String repoUrl, String resourceName, long contentLength) {
        return new TransferResource(repoId, repoUrl, resourceName, (Path) null, null, null)
                .setContentLength(contentLength);
    }

    private static TransferEvent startedEvent(TransferResource resource) throws Exception {
        return new TransferEvent.Builder(session(), resource)
                .setType(TransferEvent.EventType.STARTED)
                .setRequestType(TransferEvent.RequestType.GET)
                .build();
    }

    private static TransferEvent succeededEvent(TransferResource resource, long bytes)
            throws Exception {
        return new TransferEvent.Builder(session(), resource)
                .setType(TransferEvent.EventType.SUCCEEDED)
                .setRequestType(TransferEvent.RequestType.GET)
                .setTransferredBytes(bytes)
                .build();
    }

    private static TransferEvent failedEvent(TransferResource resource, Exception cause)
            throws Exception {
        return new TransferEvent.Builder(session(), resource)
                .setType(TransferEvent.EventType.FAILED)
                .setRequestType(TransferEvent.RequestType.GET)
                .setException(cause)
                .build();
    }

    // ─── transferStarted ──────────────────────────────────────────────────────

    @Test
    @DisplayName("transferStarted logs Downloading from repoId and full URL at INFO")
    void transferStartedLogsDownloadingFromRepoIdAndFullUrlAtInfo() throws Exception {
        CapturingLogger log = new CapturingLogger();
        TransferResource r = resource();
        new MavenTransferListener(log).transferStarted(startedEvent(r));

        List<String> messages = log.messages();
        assertTrue(
                messages.stream()
                        .anyMatch(msg ->
                                msg.startsWith("Downloading from central:")
                                        && msg.contains("https://repo.maven.apache.org/maven2/")
                                        && msg.contains("rewrite-core-8.75.3.jar")),
                "Expected 'Downloading from central: ...' log; got: " + messages);
    }

    @Test
    @DisplayName("transferStarted uses repoId from resource")
    void transferStartedUsesRepoIdFromResource() throws Exception {
        CapturingLogger log = new CapturingLogger();
        TransferResource r = resource("extra-0", "https://private.example.com/maven2/");
        new MavenTransferListener(log).transferStarted(startedEvent(r));

        List<String> messages = log.messages();
        assertTrue(
                messages.stream().anyMatch(it -> it.startsWith("Downloading from extra-0:")),
                "Expected 'Downloading from extra-0:' log; got: " + messages);
    }

    @Test
    @DisplayName("transferStarted is logged at INFO level")
    void transferStartedIsLoggedAtInfoLevel() throws Exception {
        CapturingLogger log = new CapturingLogger();
        new MavenTransferListener(log).transferStarted(startedEvent(resource()));

        List<String> levels = log.levels();
        assertTrue(levels.contains("INFO"), "Expected INFO level; got: " + levels);
    }

    // ─── transferSucceeded ────────────────────────────────────────────────────

    @Test
    @DisplayName("transferSucceeded logs Downloaded from repoId and full URL at INFO")
    void transferSucceededLogsDownloadedFromRepoIdAndFullUrlAtInfo() throws Exception {
        CapturingLogger log = new CapturingLogger();
        TransferResource r = resource(5_120);
        new MavenTransferListener(log).transferSucceeded(succeededEvent(r, 5_120));

        List<String> messages = log.messages();
        assertTrue(
                messages.stream()
                        .anyMatch(msg ->
                                msg.startsWith("Downloaded from central:")
                                        && msg.contains("rewrite-core-8.75.3.jar")),
                "Expected 'Downloaded from central: ...' log; got: " + messages);
    }

    @Test
    @DisplayName("transferSucceeded includes file size in parentheses")
    void transferSucceededIncludesFileSizeInParentheses() throws Exception {
        CapturingLogger log = new CapturingLogger();
        TransferResource r = resource(2_048);
        new MavenTransferListener(log).transferSucceeded(succeededEvent(r, 2_048));

        List<String> messages = log.messages();
        assertTrue(
                messages.stream().anyMatch(it -> it.contains("(") && it.contains("kB")),
                "Expected size in parentheses like '(2 kB at ...)'; got: " + messages);
    }

    @Test
    @DisplayName("transferSucceeded is logged at INFO level")
    void transferSucceededIsLoggedAtInfoLevel() throws Exception {
        CapturingLogger log = new CapturingLogger();
        TransferResource r = resource(1_000);
        new MavenTransferListener(log).transferSucceeded(succeededEvent(r, 1_000));

        List<String> levels = log.levels();
        assertTrue(levels.contains("INFO"), "Expected INFO level; got: " + levels);
    }

    // ─── transferFailed ───────────────────────────────────────────────────────

    @Test
    @DisplayName("transferFailed logs at WARN level")
    void transferFailedLogsAtWarnLevel() throws Exception {
        CapturingLogger log = new CapturingLogger();
        TransferResource r = resource();
        new MavenTransferListener(log)
                .transferFailed(failedEvent(r, new Exception("connection refused")));

        List<String> levels = log.levels();
        assertTrue(levels.contains("WARN"), "Expected WARN level; got: " + levels);
    }

    @Test
    @DisplayName("transferFailed log message contains resource URL and error")
    void transferFailedLogMessageContainsResourceUrlAndError() throws Exception {
        CapturingLogger log = new CapturingLogger();
        TransferResource r = resource();
        new MavenTransferListener(log)
                .transferFailed(failedEvent(r, new Exception("connection refused")));

        List<String> messages = log.messages();
        assertTrue(
                messages.stream()
                        .anyMatch(msg ->
                                msg.contains("rewrite-core-8.75.3.jar")
                                        && msg.contains("connection refused")),
                "Expected failed message with URL and error; got: " + messages);
    }

    @Test
    @DisplayName("transferFailed logs ArtifactNotFoundException at DEBUG not WARN")
    void transferFailedLogsArtifactNotFoundExceptionAtDebugNotWarn() throws Exception {
        CapturingLogger log = new CapturingLogger();
        TransferResource r = resource();
        DefaultArtifact artifact = new DefaultArtifact("log4j:log4j:1.2.17.redhat-00008");
        new MavenTransferListener(log)
                .transferFailed(
                        failedEvent(
                                r,
                                new ArtifactNotFoundException(artifact, "not found in central")));

        List<String> levels = log.levels();
        assertTrue(levels.contains("DEBUG"), "Expected DEBUG level; got: " + levels);
        assertFalse(levels.contains("WARN"), "Expected no WARN level; got: " + levels);
    }

    @Test
    @DisplayName("transferFailed logs MetadataNotFoundException at DEBUG not WARN")
    void transferFailedLogsMetadataNotFoundExceptionAtDebugNotWarn() throws Exception {
        CapturingLogger log = new CapturingLogger();
        TransferResource r = resource();
        DefaultMetadata metadata =
                new DefaultMetadata(
                        "org.springframework.osgi",
                        "log4j.osgi",
                        "1.2.15-SNAPSHOT",
                        "maven-metadata.xml",
                        Metadata.Nature.RELEASE_OR_SNAPSHOT);
        new MavenTransferListener(log)
                .transferFailed(
                        failedEvent(r, new MetadataNotFoundException(metadata, null, "not found")));

        List<String> levels = log.levels();
        assertTrue(levels.contains("DEBUG"), "Expected DEBUG level; got: " + levels);
        assertFalse(levels.contains("WARN"), "Expected no WARN level; got: " + levels);
    }
}
