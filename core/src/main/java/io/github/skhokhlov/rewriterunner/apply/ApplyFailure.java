package io.github.skhokhlov.rewriterunner.apply;

/** A change that could not be applied to a target. */
public record ApplyFailure(ChangeKind kind, String path, String cause) {}
