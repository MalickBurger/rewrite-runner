package io.github.skhokhlov.rewriterunner.config;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;

import java.time.Duration;

/**
 * Deserializes {@link Duration} configuration values through {@link DurationParser}.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class DurationConfigDeserializer extends StdDeserializer<Duration> {
    public DurationConfigDeserializer() {
        super(Duration.class);
    }

    @Override
    public Duration deserialize(JsonParser p, DeserializationContext ctxt) {
        String currentName = p.currentName();
        String fieldName = currentName != null ? currentName : "duration";
        String value;
        if (p.currentToken().isNumeric()) {
            value = Long.toString(p.getLongValue());
        } else {
            value = p.getValueAsString();
            if (value == null) {
                throw new IllegalArgumentException(fieldName + " must be a duration string");
            }
        }
        return DurationParser.parse(value, fieldName);
    }
}
