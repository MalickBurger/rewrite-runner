package io.github.skhokhlov.rewriterunner;

import org.eclipse.aether.transfer.AbstractTransferListener;
import org.eclipse.aether.transfer.ArtifactNotFoundException;
import org.eclipse.aether.transfer.MetadataNotFoundException;
import org.eclipse.aether.transfer.TransferEvent;
import org.eclipse.aether.transfer.TransferResource;

import java.time.Duration;
import java.time.Instant;

/**
 * Logs Maven artifact download progress in the same format Maven itself uses:
 *
 * <pre>
 * Downloading from central: https://repo.maven.apache.org/maven2/org/foo/bar-1.0.jar
 * Downloaded from central: https://repo.maven.apache.org/maven2/org/foo/bar-1.0.jar (5 kB at 234 kB/s)
 * </pre>
 *
 * <p>Only GET requests (downloads) are logged; PUT uploads are silently ignored.
 */
public final class MavenTransferListener extends AbstractTransferListener {
    private final RunnerLogger logger;

    public MavenTransferListener(RunnerLogger logger) {
        this.logger = logger;
    }

    public RunnerLogger getLogger() {
        return logger;
    }

    @Override
    public void transferStarted(TransferEvent event) {
        if (event.getRequestType() != TransferEvent.RequestType.GET) {
            return;
        }
        TransferResource r = event.getResource();
        logger.info(
                "Downloading from "
                        + r.getRepositoryId()
                        + ": "
                        + r.getRepositoryUrl()
                        + r.getResourceName());
    }

    @Override
    public void transferSucceeded(TransferEvent event) {
        if (event.getRequestType() != TransferEvent.RequestType.GET) {
            return;
        }
        TransferResource r = event.getResource();
        long bytes = event.getTransferredBytes();
        long elapsedMs = Duration.between(r.getStartTime(), Instant.now()).toMillis();
        String size = formatBytes(bytes);
        String speed = elapsedMs > 0 ? formatBytes(bytes * 1_000L / elapsedMs) + "/s" : "?";
        logger.info(
                "Downloaded from "
                        + r.getRepositoryId()
                        + ": "
                        + r.getRepositoryUrl()
                        + r.getResourceName()
                        + " to "
                        + r.getPath()
                        + " ("
                        + size
                        + " at "
                        + speed
                        + ")");
    }

    @Override
    public void transferFailed(TransferEvent event) {
        TransferResource r = event.getResource();
        Exception exception = event.getException();
        String errMsg =
                exception == null || exception.getMessage() == null
                        ? "unknown error"
                        : exception.getMessage();
        String msg =
                "Failed to download " + r.getRepositoryUrl() + r.getResourceName() + ": " + errMsg;
        if (exception instanceof ArtifactNotFoundException
                || exception instanceof MetadataNotFoundException) {
            logger.debug(msg);
        } else {
            logger.warn(msg);
        }
    }

    private String formatBytes(long bytes) {
        if (bytes < 1_024) {
            return bytes + " B";
        }
        if (bytes < 1_024 * 1_024) {
            return (bytes / 1_024) + " kB";
        }
        return String.format("%.1f MB", (double) bytes / (1_024 * 1_024));
    }
}
