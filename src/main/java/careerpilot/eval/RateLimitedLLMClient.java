package careerpilot.eval;

import careerpilot.ai.LLMClient;
import careerpilot.ai.LLMException;
import careerpilot.ai.LLMRequest;
import careerpilot.ai.LLMResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;

/** Shared rolling-window limiter for all eval model attempts. */
public final class RateLimitedLLMClient implements LLMClient {
    private static final long WINDOW_NANOS = Duration.ofSeconds(60).toNanos();
    private final LLMClient wrapped;
    private final int maxCalls;
    private final LongSupplier nanoTime;
    private final Sleeper sleeper;
    private final Deque<Long> calls = new ArrayDeque<>();

    @FunctionalInterface interface Sleeper { void sleep(long millis) throws InterruptedException; }

    public RateLimitedLLMClient(LLMClient wrapped, int maxCalls) {
        this(wrapped, maxCalls, System::nanoTime, Thread::sleep);
    }

    RateLimitedLLMClient(LLMClient wrapped, int maxCalls, LongSupplier nanoTime, Sleeper sleeper) {
        if (maxCalls < 1) throw new IllegalArgumentException("maxCalls must be positive");
        this.wrapped = wrapped; this.maxCalls = maxCalls; this.nanoTime = nanoTime; this.sleeper = sleeper;
    }

    @Override public String modelName() { return wrapped.modelName(); }

    @Override public LLMResponse generate(LLMRequest request) {
        acquireSlot();
        return wrapped.generate(request);
    }

    private synchronized void acquireSlot() {
        while (true) {
            long now = nanoTime.getAsLong();
            while (!calls.isEmpty() && now - calls.peekFirst() >= WINDOW_NANOS) calls.removeFirst();
            if (calls.size() < maxCalls) { calls.addLast(now); return; }
            long waitNanos = WINDOW_NANOS - (now - calls.peekFirst());
            long waitMillis = Math.max(1, (waitNanos + 999_999) / 1_000_000);
            long remaining = DeadlineLLMClient.remainingNanos();
            if (remaining <= 0 || waitNanos > remaining) {
                throw new LLMException("Rate limit reached; another model call would exceed this input's time limit.", false);
            }
            try {
                sleeper.sleep(waitMillis);
                EvalWaits.add(waitMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LLMException("Interrupted while waiting for the model rate limit.", false);
            }
        }
    }
}
