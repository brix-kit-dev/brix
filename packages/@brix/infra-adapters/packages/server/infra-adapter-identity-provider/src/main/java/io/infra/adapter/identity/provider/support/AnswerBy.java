package io.infra.adapter.identity.provider.support;

import java.time.Duration;

/**
 * Until when the BFF waits for the new tokens of a session. A refresh token works once; presented
 * again it counts as stolen and ends the login (identity-auth {@code BRX-IA-SESSION-001}). So the
 * token endpoint must not use up the token of a renewal that the BFF has given up, because the BFF
 * asks again with it. The BFF names the time in a parameter of its request, which any other
 * authorization server ignores (RFC 6749 §3.2), and the thread that carries the request out knows
 * it until then. Both are one process and go by one clock (standard-link plan point 45c-5, D290).
 *
 * @since 3.4.0
 */
public final class AnswerBy {

    /** The parameter: milliseconds since the epoch. */
    public static final String PARAMETER = "brix_answer_by";

    private static final ThreadLocal<Long> TIME = new ThreadLocal<>();

    private AnswerBy() {
    }

    /** The parameter's value for an answer that is ready within that time from now. */
    public static String within(Duration wait) {
        return String.valueOf(System.currentTimeMillis() + wait.toMillis());
    }

    /** This thread carries out a request with that parameter, or none when the request names no time. */
    static void begin(String parameter) {
        if (parameter == null) {
            TIME.remove();
        } else {
            TIME.set(Long.valueOf(parameter));
        }
    }

    static void end() {
        TIME.remove();
    }

    /** Whether the request that this thread carries out names a time that has passed. */
    public static boolean passed() {
        Long time = TIME.get();
        return time != null && System.currentTimeMillis() > time;
    }
}
