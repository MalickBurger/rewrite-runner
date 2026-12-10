package io.github.skhokhlov.rewriterunner;

/**
 * Rethrows a checked exception unchanged, the way Kotlin let it propagate.
 *
 * <p>Kotlin has no checked exceptions, so the original code let {@link InterruptedException},
 * {@link java.io.IOException} and reflective failures cross every layer untouched. Wrapping them
 * would change the exception type a caller observes; declaring them would change every signature on
 * the way up. This helper keeps both the type and the signatures as they were.
 *
 * <p>Internal API: not part of the supported library surface.
 */
public final class Unchecked {
    private Unchecked() {}

    /**
     * Throws {@code throwable} as-is. The return type lets callers write {@code throw
     * Unchecked.rethrow(e);} so the compiler knows the statement does not complete.
     */
    public static RuntimeException rethrow(Throwable throwable) {
        return sneaky(throwable);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(Throwable throwable) throws T {
        throw (T) throwable;
    }
}
