package io.github.skhokhlov.rewriterunner.execution;

import tools.jackson.databind.json.JsonMapper;

/** Internal API: not part of the supported library surface. */
public final class WorkerJson {
    // NOTE(java-port): the Kotlin mapper registered KotlinModule; the wire types are records now,
    // which Jackson 3 binds natively.
    public static final JsonMapper MAPPER = JsonMapper.builder().build();

    private WorkerJson() {}

    public static <T> T read(String text, Class<T> type) {
        return MAPPER.readValue(text, type);
    }

    public static String write(Object value) {
        return MAPPER.writeValueAsString(value);
    }
}
