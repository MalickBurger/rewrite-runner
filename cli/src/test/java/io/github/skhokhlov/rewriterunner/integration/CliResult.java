package io.github.skhokhlov.rewriterunner.integration;

public record CliResult(int exitCode, String stdout, String stderr) {}
