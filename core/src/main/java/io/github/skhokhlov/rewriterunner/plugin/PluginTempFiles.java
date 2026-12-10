package io.github.skhokhlov.rewriterunner.plugin;

import io.github.skhokhlov.rewriterunner.Unchecked;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/** Internal API: not part of the supported library surface. */
public final class PluginTempFiles {
    private static final Set<PosixFilePermission> PRIVATE_TEMP_FILE_PERMISSIONS =
            Collections.unmodifiableSet(
                    new LinkedHashSet<>(
                            List.of(
                                    PosixFilePermission.OWNER_READ,
                                    PosixFilePermission.OWNER_WRITE)));

    private static final Set<PosixFilePermission> PRIVATE_TEMP_DIRECTORY_PERMISSIONS =
            plus(PRIVATE_TEMP_FILE_PERMISSIONS, PosixFilePermission.OWNER_EXECUTE);

    private PluginTempFiles() {}

    /** Internal API: not part of the supported library surface. */
    public static Path createPrivateTempFile(String prefix, String suffix) {
        Path created;
        try {
            created = Files.createTempFile(prefix, suffix, privateTempFileAttributes());
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        return secureCreatedPath(created, false);
    }

    /** Internal API: not part of the supported library surface. */
    public static Path createPrivateTempFile(Path directory, String prefix, String suffix) {
        Path created;
        try {
            created = Files.createTempFile(directory, prefix, suffix, privateTempFileAttributes());
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        return secureCreatedPath(created, false);
    }

    /** Internal API: not part of the supported library surface. */
    public static Path createPrivateTempDirectory(String prefix) {
        Path created;
        try {
            created = Files.createTempDirectory(prefix, privateTempDirectoryAttributes());
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        return secureCreatedPath(created, true);
    }

    /** Internal API: not part of the supported library surface. */
    public static void deleteRecursively(Path path) {
        if (!Files.exists(path)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(path)) {
            stream.sorted(Comparator.reverseOrder())
                    .forEach(entry -> {
                        try {
                            Files.deleteIfExists(entry);
                        } catch (IOException e) {
                            throw Unchecked.rethrow(e);
                        }
                    });
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
    }

    /** Internal API: not part of the supported library surface. */
    public static @Nullable Path createRewriteConfigFile(@Nullable String content) {
        if (content == null) {
            return null;
        }
        Path configFile = createPrivateTempFile("rewrite-runner-config-", ".yml");
        try {
            // NOTE(java-port): File.writeText encodes with replacement like getBytes;
            // Files.writeString
            // would throw on an unpaired surrogate instead.
            Files.write(configFile, content.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw Unchecked.rethrow(e);
        }
        return configFile;
    }

    /** Internal API: not part of the supported library surface. */
    public static String pluginFailureMessage(String action, @Nullable Integer exitCode) {
        if (exitCode == null) {
            return action + " did not start or timed out";
        } else {
            return action + " exited with " + exitCode;
        }
    }

    private static FileAttribute<?>[] privateTempFileAttributes() {
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            return new FileAttribute<?>[] {
                PosixFilePermissions.asFileAttribute(PRIVATE_TEMP_FILE_PERMISSIONS)
            };
        } else {
            return new FileAttribute<?>[0];
        }
    }

    private static FileAttribute<?>[] privateTempDirectoryAttributes() {
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            return new FileAttribute<?>[] {
                PosixFilePermissions.asFileAttribute(PRIVATE_TEMP_DIRECTORY_PERMISSIONS)
            };
        } else {
            return new FileAttribute<?>[0];
        }
    }

    /**
     * Restricts temporary transport paths after creation as well as at creation time. POSIX
     * creation attributes avoid a permissive creation mode; the explicit set also protects
     * providers that do not honor the supplied attribute. Windows has no POSIX view, so replace the
     * ACL with one owner entry and make that entry inheritable for worker-created request/response
     * files.
     */
    private static Path secureCreatedPath(Path path, boolean directory) {
        try {
            restrictToOwner(path, directory);
            path.toFile().deleteOnExit();
            return path;
        } catch (Exception failure) {
            try {
                if (directory) {
                    deleteRecursively(path);
                } else {
                    Files.deleteIfExists(path);
                }
            } catch (Exception ignored) {
                // NOTE(java-port): runCatching { } — a cleanup failure is discarded.
            }
            throw Unchecked.rethrow(failure);
        }
    }

    private static void restrictToOwner(Path path, boolean directory) throws IOException {
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(
                    path,
                    directory ? PRIVATE_TEMP_DIRECTORY_PERMISSIONS : PRIVATE_TEMP_FILE_PERMISSIONS);
            return;
        }

        AclFileAttributeView aclView = Files.getFileAttributeView(path, AclFileAttributeView.class);
        if (aclView == null) {
            throw new IOException(
                    "Filesystem does not support owner-only ACLs for private temp paths");
        }
        Set<AclEntryFlag> flags;
        if (directory) {
            flags =
                    new LinkedHashSet<>(
                            List.of(AclEntryFlag.FILE_INHERIT, AclEntryFlag.DIRECTORY_INHERIT));
        } else {
            flags = Set.of();
        }
        AclEntry ownerEntry =
                AclEntry.newBuilder()
                        .setType(AclEntryType.ALLOW)
                        .setPrincipal(Files.getOwner(path))
                        .setPermissions(
                                new LinkedHashSet<>(Arrays.asList(AclEntryPermission.values())))
                        .setFlags(flags)
                        .build();
        aclView.setAcl(List.of(ownerEntry));
    }

    private static Set<PosixFilePermission> plus(
            Set<PosixFilePermission> set, PosixFilePermission element) {
        LinkedHashSet<PosixFilePermission> result = new LinkedHashSet<>(set);
        result.add(element);
        return Collections.unmodifiableSet(result);
    }
}
