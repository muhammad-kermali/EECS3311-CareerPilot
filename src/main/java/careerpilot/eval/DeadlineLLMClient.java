package careerpilot.eval;

import careerpilot.ai.LLMClient;
import careerpilot.ai.LLMException;
import careerpilot.ai.LLMRequest;
import careerpilot.ai.LLMResponse;
import java.time.Duration;

/** Passes each attempt's hard timeout into the synchronous provider call and enforces the input deadline. */
public final class DeadlineLLMClient implements LLMClient {
    private static final ThreadLocal<Long> DEADLINE = new ThreadLocal<>();
    private static final long RETRY_MIN_REMAINING_NANOS = Duration.ofSeconds(10).toNanos();
    private final LLMClient wrapped;
    private final Duration callLimit;

    public DeadlineLLMClient(LLMClient wrapped, long callLimitMillis) {
        this(wrapped, Duration.ofMillis(callLimitMillis));
    }

    public DeadlineLLMClient(LLMClient wrapped, Duration callLimit) {
        if (callLimit == null || callLimit.isZero() || callLimit.isNegative()) throw new IllegalArgumentException("callLimit must be positive");
        this.wrapped = wrapped;
        this.callLimit = callLimit.compareTo(Duration.ofSeconds(30)) > 0 ? Duration.ofSeconds(30) : callLimit;
    }

    public static void beginInput(long deadlineNanos) { DEADLINE.set(deadlineNanos); }
    public static void endInput() { DEADLINE.remove(); }
    @Override public String modelName() { return wrapped.modelName(); }

    @Override public LLMResponse generate(LLMRequest request) {
        for (int attempt = 0; attempt < 2; attempt++) {
            long remaining = remainingNanos();
            if (remaining <= 0) throw new LLMException("The input time limit was reached before the model call.", true);
            Duration timeout = Duration.ofNanos(Math.min(callLimit.toNanos(), remaining));
            try {
                return wrapped.generate(request.withTimeout(timeout));
            } catch (LLMException e) {
                long afterAttempt = remainingNanos();
                if (attempt == 0 && e.isRetryable()) {
                    long retryMillis = e.httpStatus() != null && e.httpStatus() == 429
                            ? (e.retryDelay() == null ? 15_000 : e.retryDelay().toMillis()) : 0;
                    long retryNanos = Duration.ofMillis(Math.max(0, retryMillis)).toNanos();
                    if (afterAttempt >= retryNanos + RETRY_MIN_REMAINING_NANOS) {
                        if (retryMillis > 0) {
                            try { Thread.sleep(retryMillis); EvalWaits.add(retryMillis); }
                            catch (InterruptedException interrupted) {
                                Thread.currentThread().interrupt();
                                throw new LLMException("The model retry wait was interrupted.", false);
                            }
                        }
                        continue;
                    }
                }
                throw e;
            }
        }
        throw new LLMException("The model call failed after one retry.", false);
    }

    static long remainingNanos() {
        Long deadline = DEADLINE.get();
        return deadline == null ? Long.MAX_VALUE : deadline - System.nanoTime();
    }
}
