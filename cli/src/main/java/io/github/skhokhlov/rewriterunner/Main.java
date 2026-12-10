package io.github.skhokhlov.rewriterunner;

import io.github.skhokhlov.rewriterunner.cli.RunCommand;

import picocli.CommandLine;

/** CLI entry point (was the Kotlin file facade {@code MainKt}). */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        int exitCode = new CommandLine(new RunCommand()).execute(args);
        System.exit(exitCode);
    }
}
