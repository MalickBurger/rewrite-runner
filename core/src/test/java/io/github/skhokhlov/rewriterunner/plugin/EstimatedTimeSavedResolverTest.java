package io.github.skhokhlov.rewriterunner.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

class EstimatedTimeSavedResolverTest {
    @Test
    @DisplayName("first strictly positive source wins")
    void firstStrictlyPositiveSourceWins() throws Exception {
        assertEquals(
                Duration.ofSeconds(30),
                EstimatedTimeSavedResolver.resolve(
                        List.of(() -> Duration.ofSeconds(30), () -> Duration.ofSeconds(60))));
    }

    @Test
    @DisplayName("zero falls through to a later positive source")
    void zeroFallsThroughToALaterPositiveSource() throws Exception {
        assertEquals(
                Duration.ofMinutes(5),
                EstimatedTimeSavedResolver.resolve(
                        List.of(() -> Duration.ZERO, () -> Duration.ofMinutes(5))));
    }

    @Test
    @DisplayName("all non-positive or absent sources resolve to null")
    void allNonPositiveOrAbsentSourcesResolveToNull() throws Exception {
        List<Supplier<@Nullable Duration>> sources = List.of(() -> null, () -> Duration.ZERO);
        assertNull(EstimatedTimeSavedResolver.resolve(sources));
    }

    @Test
    @DisplayName("empty source list resolves to null")
    void emptySourceListResolvesToNull() throws Exception {
        assertNull(EstimatedTimeSavedResolver.resolve(List.of()));
    }

    @Test
    @DisplayName("later sources are not invoked once a positive source is found")
    void laterSourcesAreNotInvokedOnceAPositiveSourceIsFound() throws Exception {
        boolean[] laterInvoked = {false};

        Duration result =
                EstimatedTimeSavedResolver.resolve(
                        List.of(
                                () -> Duration.ofSeconds(1),
                                () -> {
                                    laterInvoked[0] = true;
                                    return Duration.ofSeconds(2);
                                }));

        assertEquals(Duration.ofSeconds(1), result);
        assertEquals(false, laterInvoked[0]);
    }
}
