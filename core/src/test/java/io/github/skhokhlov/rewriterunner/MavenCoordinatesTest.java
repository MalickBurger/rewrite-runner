package io.github.skhokhlov.rewriterunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.eclipse.aether.artifact.DefaultArtifact;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class MavenCoordinatesTest {

    @Test
    @DisplayName("tryParse returns a DefaultArtifact for a well-formed coordinate")
    void tryParseReturnsADefaultArtifactForAWellFormedCoordinate() {
        DefaultArtifact artifact = MavenCoordinates.tryParse("com.example:lib:1.2.3");
        assertNotNull(artifact, "Well-formed coordinate should parse");
        assertEquals("com.example", artifact.getGroupId());
        assertEquals("lib", artifact.getArtifactId());
        assertEquals("1.2.3", artifact.getVersion());
    }

    @Test
    @DisplayName("tryParse returns null for a coordinate with an illegal URI character")
    void tryParseReturnsNullForACoordinateWithAnIllegalUriCharacter() {
        // Space in artifactId — DefaultArtifact runs URI.create internally and rejects it.
        DefaultArtifact artifact = MavenCoordinates.tryParse("com.example:bad name:1.0");
        assertNull(artifact, "Coordinate with illegal URI char must return null");
    }

    @Test
    @DisplayName("tryParse returns null for a structurally malformed coordinate")
    void tryParseReturnsNullForAStructurallyMalformedCoordinate() {
        // Single segment — not a valid groupId:artifactId[:version] form.
        DefaultArtifact artifact = MavenCoordinates.tryParse("notacoord");
        assertNull(artifact, "Structurally malformed coordinate must return null");
    }

    @Test
    @DisplayName("tryParse handles blank input by returning null")
    void tryParseHandlesBlankInputByReturningNull() {
        assertNull(MavenCoordinates.tryParse(""));
    }
}
