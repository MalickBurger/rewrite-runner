package io.github.skhokhlov.rewriterunner.apply;

/** A change that was successfully applied to a target. */
public record AppliedChange(ChangeKind kind, String path) {}
