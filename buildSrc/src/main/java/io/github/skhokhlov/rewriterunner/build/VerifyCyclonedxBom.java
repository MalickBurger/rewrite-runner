package io.github.skhokhlov.rewriterunner.build;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.cyclonedx.Version;
import org.cyclonedx.exception.ParseException;
import org.cyclonedx.model.Bom;
import org.cyclonedx.model.Component;
import org.cyclonedx.model.Dependency;
import org.cyclonedx.model.License;
import org.cyclonedx.model.LicenseChoice;
import org.cyclonedx.model.Metadata;
import org.cyclonedx.parsers.JsonParser;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

@DisableCachingByDefault(because = "Verification tasks have no outputs")
public abstract class VerifyCyclonedxBom extends DefaultTask {
    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getBomFile();

    @Input
    public abstract Property<String> getExpectedGroup();

    @Input
    public abstract Property<String> getExpectedName();

    @Input
    public abstract Property<String> getExpectedVersion();

    @TaskAction
    public void verifyBom() throws ParseException, IOException {
        File file = getBomFile().get().getAsFile();
        JsonParser parser = new JsonParser();
        List<ParseException> validationErrors = parser.validate(file, Version.VERSION_16);
        if (!validationErrors.isEmpty()) {
            String details =
                    validationErrors.stream()
                            .limit(5)
                            .map(error -> "- " + error.getMessage())
                            .collect(Collectors.joining("\n"));
            throw new GradleException("Invalid CycloneDX 1.6 SBOM at " + file + ":\n" + details);
        }

        Bom bom = parser.parse(file);
        Metadata metadata = bom.getMetadata();
        Component component = metadata == null ? null : metadata.getComponent();
        if (component == null) {
            throw new GradleException("CycloneDX SBOM at " + file + " has no metadata component");
        }

        verifyValue("group", getExpectedGroup().get(), component.getGroup(), file);
        verifyValue("name", getExpectedName().get(), component.getName(), file);
        verifyValue("version", getExpectedVersion().get(), component.getVersion(), file);

        if (bom.getComponents() == null || bom.getComponents().isEmpty()) {
            throw new GradleException(
                    "CycloneDX SBOM at " + file + " contains no dependency components");
        }
        if (bom.getDependencies() == null || bom.getDependencies().isEmpty()) {
            throw new GradleException("CycloneDX SBOM at " + file + " contains no dependency graph");
        }

        Set<String> licenseIds = new LinkedHashSet<>();
        LicenseChoice licenses = metadata.getLicenses();
        if (licenses != null && licenses.getLicenses() != null) {
            for (License license : licenses.getLicenses()) {
                if (license.getId() != null) {
                    licenseIds.add(license.getId());
                }
            }
        }
        if (!licenseIds.contains("Apache-2.0")) {
            throw new GradleException(
                    "CycloneDX SBOM at "
                            + file
                            + " does not identify the project license as Apache-2.0");
        }

        String rootReference = component.getBomRef();
        if (rootReference == null
                || rootReference.isBlank()
                || bom.getDependencies().stream()
                        .map(Dependency::getRef)
                        .noneMatch(ref -> Objects.equals(ref, rootReference))) {
            throw new GradleException(
                    "CycloneDX SBOM at "
                            + file
                            + " has no dependency graph entry for its root component");
        }
    }

    private void verifyValue(String label, String expected, String actual, File file) {
        if (!Objects.equals(actual, expected)) {
            throw new GradleException(
                    "CycloneDX SBOM at "
                            + file
                            + " has metadata component "
                            + label
                            + " '"
                            + actual
                            + "'; expected '"
                            + expected
                            + "'");
        }
    }
}
