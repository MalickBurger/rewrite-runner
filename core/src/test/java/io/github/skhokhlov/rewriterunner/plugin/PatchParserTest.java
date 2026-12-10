package io.github.skhokhlov.rewriterunner.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

class PatchParserTest {
    @Test
    @DisplayName("splits git patch into per-file diffs")
    void splitsGitPatchIntoPerFileDiffs() throws Exception {
        String patch =
                """
                diff --git a/src/A.java b/src/A.java
                index 1111111..2222222 100644
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1 +1 @@
                -class A {}
                +class A { }
                diff --git a/src/B.java b/src/B.java
                index 3333333..4444444 100644
                --- a/src/B.java
                +++ b/src/B.java
                @@ -1 +1 @@
                -class B {}
                +class B { }\
                """;

        Map<Path, String> diffs = PatchParser.parse(patch);

        assertEquals(Set.of(Path.of("src/A.java"), Path.of("src/B.java")), diffs.keySet());
        assertTrue(getValue(diffs, Path.of("src/A.java")).contains("+class A { }"));
        assertTrue(getValue(diffs, Path.of("src/B.java")).contains("+class B { }"));
    }

    @Test
    @DisplayName("uses plus header path for newly created file")
    void usesPlusHeaderPathForNewlyCreatedFile() throws Exception {
        String patch =
                """
                diff --git a/new.txt b/new.txt
                new file mode 100644
                index 0000000..1111111
                --- /dev/null
                +++ b/new.txt
                @@ -0,0 +1 @@
                +hello\
                """;

        Map<Path, String> diffs = PatchParser.parse(patch);

        assertEquals(Set.of(Path.of("new.txt")), diffs.keySet());
    }

    @Test
    @DisplayName("uses minus header path for deleted file")
    void usesMinusHeaderPathForDeletedFile() throws Exception {
        String patch =
                """
                diff --git a/old.txt b/old.txt
                deleted file mode 100644
                index 1111111..0000000
                --- a/old.txt
                +++ /dev/null
                @@ -1 +0,0 @@
                -hello\
                """;

        Map<Path, String> diffs = PatchParser.parse(patch);

        assertEquals(Set.of(Path.of("old.txt")), diffs.keySet());
    }

    @Test
    @DisplayName("empty patch returns empty map")
    void emptyPatchReturnsEmptyMap() throws Exception {
        assertEquals(Map.of(), PatchParser.parse(""));
    }

    /** Kotlin's {@code Map.getValue}. */
    private static String getValue(Map<Path, String> map, Path key) {
        String value = map.get(key);
        if (value == null) {
            throw new NoSuchElementException("Key " + key + " is missing in the map.");
        }
        return value;
    }
}
