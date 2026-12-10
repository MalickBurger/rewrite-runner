package io.github.skhokhlov.rewriterunner.config;

import io.github.skhokhlov.rewriterunner.ExecutionMode;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;

/**
 * Accepts the documented lower-case YAML spelling such as {@code mode: forked}.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class ExecutionModeConfigDeserializer extends StdDeserializer<ExecutionMode> {
    public ExecutionModeConfigDeserializer() {
        super(ExecutionMode.class);
    }

    @Override
    public ExecutionMode deserialize(JsonParser p, DeserializationContext ctxt) {
        String value = p.getValueAsString();
        if (value == null) {
            throw new IllegalArgumentException("execution.mode must be a string");
        }
        return ExecutionMode.parse(value);
    }
}
