package io.github.skhokhlov.rewriterunner.integration;

import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Enumeration;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Downloads and caches Maven and Gradle distributions for real-plugin integration tests.
 *
 * <p>Archives are stored under {@code cli/build/test-cache/toolchains/} (the Gradle build directory
 * of the {@code cli} module) so {@code ./gradlew clean} clears them. Extraction is guarded by a
 * {@code FileLock}-based marker so concurrent test workers never race on the same archive.
 *
 * <p>Version sourcing:
 *
 * <ul>
 *   <li>{@link #MAVEN_VERSION} pins the current Maven 3.9.x LTS.
 *   <li>{@link #gradleVersion()} is supplied by the build via the {@code
 *       rewriterunner.test.gradleVersion} system property, which {@code cli/build.gradle.kts} reads
 *       from {@code gradle/wrapper/gradle-wrapper.properties}. Bumping the project's Gradle wrapper
 *       automatically updates the real-plugin test toolchain — there is no separate pin to keep in
 *       sync. When the system property is absent (rare: running tests outside Gradle), the property
 *       file at the repo root is read directly as a fallback.
 * </ul>
 */
public final class ToolchainCache {
    public static final String MAVEN_VERSION = "3.9.9";

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 60_000;
    private static final int MAX_DOWNLOAD_ATTEMPTS = 3;
    private static final long RETRY_BACKOFF_MS = 1_000L;

    private static final Pattern WRAPPER_VERSION =
            Pattern.compile("gradle-(\\d+\\.\\d+(?:\\.\\d+)?)-(?:bin|all)\\.zip");

    private static @Nullable String gradleVersion;
    private static @Nullable Path cacheDir;

    private ToolchainCache() {}

    /** Gradle distribution version used by real-plugin tests; sourced from the project wrapper. */
    public static synchronized String gradleVersion() {
        if (gradleVersion == null) {
            gradleVersion = resolveGradleVersion();
        }
        return gradleVersion;
    }

    private static String resolveGradleVersion() {
        String property = System.getProperty("rewriterunner.test.gradleVersion");
        if (property != null && !property.isBlank()) {
            return property;
        }
        // Fallback for ad-hoc IDE runs that bypass the Gradle test task: locate the repo root
        // by walking up until we find gradle/wrapper/gradle-wrapper.properties.
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (dir != null) {
            Path candidate = dir.resolve("gradle/wrapper/gradle-wrapper.properties");
            if (Files.exists(candidate)) {
                Matcher match;
                try {
                    match = WRAPPER_VERSION.matcher(Files.readString(candidate));
                } catch (IOException e) {
                    throw Unchecked.rethrow(e);
                }
                if (match.find()) {
                    return match.group(1);
                }
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException(
                "Gradle version unavailable: pass -Drewriterunner.test.gradleVersion=<v> or run "
                        + "via ./gradlew :cli:testRealPlugin");
    }

    private static synchronized Path cacheDir() {
        if (cacheDir == null) {
            Path workDir = Path.of(System.getProperty("user.dir"));
            // When tests run, working directory is the cli module directory.
            // Fall back to a sibling cli/build if running from project root.
            Path base;
            if (Files.exists(workDir.resolve("build"))) {
                base = workDir.resolve("build/test-cache/toolchains");
            } else if (Files.exists(workDir.resolve("cli/build"))) {
                base = workDir.resolve("cli/build/test-cache/toolchains");
            } else {
                base = workDir.resolve("build/test-cache/toolchains");
            }
            try {
                Files.createDirectories(base);
            } catch (IOException e) {
                throw Unchecked.rethrow(e);
            }
            cacheDir = base;
        }
        return cacheDir;
    }

    /** Returns the extracted Maven home directory, downloading and extracting on first call. */
    public static Path mavenHome() {
        String archiveName = "apache-maven-" + MAVEN_VERSION + "-bin.zip";
        String url =
                "https://repo.maven.apache.org/maven2/org/apache/maven/"
                        + "apache-maven/"
                        + MAVEN_VERSION
                        + "/apache-maven-"
                        + MAVEN_VERSION
                        + "-bin.zip";
        return extractIfNeeded(archiveName, url, "apache-maven-" + MAVEN_VERSION);
    }

    /** Returns the extracted Gradle home directory, downloading and extracting on first call. */
    public static Path gradleHome() {
        String version = gradleVersion();
        String archiveName = "gradle-" + version + "-bin.zip";
        String url = "https://services.gradle.org/distributions/gradle-" + version + "-bin.zip";
        return extractIfNeeded(archiveName, url, "gradle-" + version);
    }

    private static Path extractIfNeeded(String archiveName, String url, String extractedDirName) {
        Path extractedDir = cacheDir().resolve(extractedDirName);
        Path markerFile = cacheDir().resolve(extractedDirName + ".done");

        if (Files.exists(markerFile) && Files.exists(extractedDir)) {
            return extractedDir;
        }

        Path lockFile = cacheDir().resolve(extractedDirName + ".lock");
        try (FileChannel ch =
                FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            FileLock lock = ch.lock();
            try {
                if (Files.exists(markerFile) && Files.exists(extractedDir)) {
                    return extractedDir;
                }

                Path archivePath = cacheDir().resolve(archiveName);
                downloadIfNeeded(archivePath, url);
                extractZip(archivePath, cacheDir());
                // Idempotent marker write: a stale `.done` left behind without its extracted
                // directory must not turn re-extraction into a FileAlreadyExistsException.
                Files.write(markerFile, new byte[0]);
            } finally {
                lock.close();
            }
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        return extractedDir;
    }

    @SuppressWarnings("deprecation") // java.net.URL(String): same call as the Kotlin original
    private static void downloadIfNeeded(Path target, String url) throws IOException {
        if (Files.exists(target) && isValidZip(target)) {
            return;
        }
        Files.deleteIfExists(target);
        Path tmp = target.getParent().resolve(target.getFileName() + ".tmp");
        // Explicit timeouts so a stalled mirror fails fast instead of hanging the lane for the
        // whole task timeout; retry with backoff so a single dropped connection on a cold CI
        // run doesn't redden the lane outright.
        Exception lastError = null;
        for (int attempt = 0; attempt < MAX_DOWNLOAD_ATTEMPTS; attempt++) {
            try {
                URLConnection conn = new URL(url).openConnection();
                conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
                conn.setReadTimeout(READ_TIMEOUT_MS);
                try (InputStream input = conn.getInputStream()) {
                    Files.copy(input, tmp, StandardCopyOption.REPLACE_EXISTING);
                }
                if (!isValidZip(tmp)) {
                    throw new IOException("Downloaded archive is not a valid ZIP: " + url);
                }
                Files.move(
                        tmp,
                        target,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (Exception e) {
                Files.deleteIfExists(tmp);
                lastError = e;
                if (attempt < MAX_DOWNLOAD_ATTEMPTS - 1) {
                    try {
                        Thread.sleep(RETRY_BACKOFF_MS * (attempt + 1));
                    } catch (InterruptedException interrupted) {
                        throw Unchecked.rethrow(interrupted);
                    }
                }
            }
        }
        throw new IOException(
                "Failed to download " + url + " after " + MAX_DOWNLOAD_ATTEMPTS + " attempts",
                lastError);
    }

    private static boolean isValidZip(Path path) {
        try {
            // Opening succeeds only if the ZIP central directory is intact; a truncated download
            // throws here. The entry count itself carries no signal (always >= 0).
            new ZipFile(path.toFile()).close();
            return true;
        } catch (ZipException e) {
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    private static void extractZip(Path archive, Path destDir) throws IOException {
        Path canonicalDest = destDir.toAbsolutePath().normalize();
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                Path outFile = canonicalDest.resolve(entry.getName()).normalize();
                if (!outFile.startsWith(canonicalDest)) {
                    throw new IOException(
                            "Zip entry '"
                                    + entry.getName()
                                    + "' would extract outside destination directory");
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(outFile);
                } else {
                    Files.createDirectories(outFile.getParent());
                    try (InputStream input = zip.getInputStream(entry)) {
                        Files.copy(input, outFile, StandardCopyOption.REPLACE_EXISTING);
                    }
                    makeExecutableIfBin(outFile, entry.getName());
                }
            }
        }
    }

    private static void makeExecutableIfBin(Path file, String entryName) throws IOException {
        if (!entryName.contains("/bin/")) {
            return;
        }
        try {
            Files.setPosixFilePermissions(
                    file,
                    Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE,
                            PosixFilePermission.GROUP_READ,
                            PosixFilePermission.GROUP_EXECUTE,
                            PosixFilePermission.OTHERS_READ,
                            PosixFilePermission.OTHERS_EXECUTE));
        } catch (UnsupportedOperationException e) {
            file.toFile().setExecutable(true);
        }
    }
}
