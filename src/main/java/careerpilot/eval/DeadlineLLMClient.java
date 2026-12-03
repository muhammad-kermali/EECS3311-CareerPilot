package careerpilot.eval;

import careerpilot.ai.*;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/** Bounds each model attempt by both the configured per-call cap and the current input deadline. */
public final class DeadlineLLMClient implements LLMClient {
    private static final InheritableThreadLocal<Long> DEADLINE = new InheritableThreadLocal<>();
    private final LLMClient wrapped;
    private final long callLimitMillis;
    public DeadlineLLMClient(LLMClient wrapped, long callLimitMillis) { this.wrapped = wrapped; this.callLimitMillis = callLimitMillis; }
    public static void beginInput(long deadlineNanos) { DEADLINE.set(deadlineNanos); }
    public static void endInput() { DEADLINE.remove(); }
    @Override public String modelName() { return wrapped.modelName(); }
    @Override public LLMResponse generate(LLMRequest request) {
        long remaining = DEADLINE.get() == null ? callLimitMillis : TimeUnit.NANOSECONDS.toMillis(DEADLINE.get() - System.nanoTime());
        long timeout = Math.min(callLimitMillis, remaining);
        if (timeout <= 0) throw new LLMException("Input time limit reached; please try a shorter request.", false);
        FutureTask<LLMResponse> task = new FutureTask<>(() -> wrapped.generate(request));
        Thread worker = new Thread(task, "careerpilot-eval-model-call"); worker.setDaemon(true); worker.start();
        try { return task.get(timeout, TimeUnit.MILLISECONDS); }
        catch (TimeoutException e) { task.cancel(true); throw new LLMException("The model call timed out; please try again.", false); }
        catch (InterruptedException e) { task.cancel(true); Thread.currentThread().interrupt(); throw new LLMException("The model call was interrupted.", false); }
        catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException r) throw r;
            throw new LLMException("The model call failed.", false);
        }
    }
}
