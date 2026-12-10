package io.github.skhokhlov.rewriterunner.plugin;

import static io.github.skhokhlov.rewriterunner.plugin.PluginTempFiles.createPrivateTempDirectory;
import static io.github.skhokhlov.rewriterunner.plugin.PluginTempFiles.createPrivateTempFile;
import static io.github.skhokhlov.rewriterunner.plugin.PluginTempFiles.deleteRecursively;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Runs in the Windows worker job as well as on POSIX, where the two permission mechanisms differ.
 */
@Tag("worker")
class PluginTempFilesTest {
    @Test
    @DisplayName("private transport directories and files are owner-only")
    void privateTransportDirectoriesAndFilesAreOwnerOnly() throws Exception {
        Path directory = createPrivateTempDirectory("rewrite-runner-private-test-");
        Path standaloneFile = createPrivateTempFile("rewrite-runner-private-test-", ".json");
        Path requestFile = createPrivateTempFile(directory, "request-", ".json");
        try {
            Files.writeString(requestFile, "repository credentials");

            assertOwnerOnly(directory, true);
            assertOwnerOnly(standaloneFile, false);
            assertOwnerOnly(requestFile, false);
        } finally {
            deleteRecursively(directory);
            Files.deleteIfExists(standaloneFile);
        }
    }

    private static void assertOwnerOnly(Path path, boolean directory) throws Exception {
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Set<PosixFilePermission> expected;
            if (directory) {
                expected =
                        Set.of(
                                PosixFilePermission.OWNER_READ,
                                PosixFilePermission.OWNER_WRITE,
                                PosixFilePermission.OWNER_EXECUTE);
            } else {
                expected = Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            }
            assertEquals(expected, Files.getPosixFilePermissions(path));
            return;
        }

        AclFileAttributeView aclView = Files.getFileAttributeView(path, AclFileAttributeView.class);
        assertNotNull(aclView, "Windows transport paths must expose an ACL view");
        UserPrincipal owner = Files.getOwner(path);
        Set<AclEntryPermission> allPermissions = EnumSet.allOf(AclEntryPermission.class);
        List<AclEntry> grantedAccess =
                aclView.getAcl().stream()
                        .filter(entry ->
                                entry.type() == AclEntryType.ALLOW
                                        && entry.permissions().stream()
                                                .anyMatch(allPermissions::contains))
                        .toList();
        assertEquals(1, grantedAccess.size(), "Only the owner may receive transport-path access");
        AclEntry ownerEntry = grantedAccess.get(0);
        assertEquals(owner, ownerEntry.principal());
        assertTrue(ownerEntry.permissions().containsAll(allPermissions));
        if (directory) {
            assertTrue(ownerEntry.flags().contains(AclEntryFlag.FILE_INHERIT));
            assertTrue(ownerEntry.flags().contains(AclEntryFlag.DIRECTORY_INHERIT));
        }
    }
}
