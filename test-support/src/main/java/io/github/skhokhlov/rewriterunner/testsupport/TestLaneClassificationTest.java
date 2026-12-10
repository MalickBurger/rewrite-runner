package io.github.skhokhlov.rewriterunner.testsupport;

import static io.github.skhokhlov.rewriterunner.testsupport.TestLaneClassification.validateLaneClassification;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

class TestLaneClassificationTest {
    @Test
    @DisplayName("ordinary test classes remain untagged by default")
    void ordinaryTestClassesRemainUntaggedByDefault() {
        validateLaneClassification("example.DefaultSpec", List.of());
    }

    @Test
    @DisplayName("every supported lane is valid")
    void everySupportedLaneIsValid() {
        for (String lane : List.of("integration", "worker", "real-plugin", "container")) {
            validateLaneClassification("example.Spec", List.of(lane));
        }
    }

    @Test
    @DisplayName("misspelled and OS tags fail rather than falling into the default lane")
    void misspelledAndOsTagsFail() {
        for (String tag : List.of("intergation", "windows", "default", "")) {
            assertThrows(
                    IllegalStateException.class,
                    () -> validateLaneClassification("example.Spec", List.of(tag)));
        }
    }

    @Test
    @DisplayName("a test class cannot belong to multiple lanes")
    void aTestClassCannotBelongToMultipleLanes() {
        assertThrows(
                IllegalStateException.class,
                () -> validateLaneClassification("example.Spec", List.of("integration", "worker")));
    }

    @Test
    @DisplayName("integration package test classes require a class lane tag")
    void integrationPackageTestClassesRequireAClassLaneTag() {
        assertThrows(
                IllegalStateException.class,
                () ->
                        validateLaneClassification(
                                "io.github.skhokhlov.rewriterunner.integration.NewSpec",
                                List.of()));
        validateLaneClassification(
                "io.github.skhokhlov.rewriterunner.integration.NewSpec", List.of("worker"));
    }

    @Test
    @DisplayName("a test class cannot use a lane absent from its module")
    void aTestClassCannotUseALaneAbsentFromItsModule() {
        assertThrows(
                IllegalStateException.class,
                () ->
                        validateLaneClassification(
                                "example.Spec", List.of("integration"), Set.of("worker")));
        validateLaneClassification("example.Spec", List.of("worker"), Set.of("worker"));
        validateLaneClassification("example.Spec", List.of(), Set.of("worker"));
    }

    @Test
    @DisplayName("integration class names do not choose a lane")
    void integrationClassNamesDoNotChooseALane() {
        validateLaneClassification("example.NewIntegrationTest", List.of());
    }
}
