package careerpilot.eval;

import careerpilot.ai.*;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RateLimitedLLMClientTest {
    @Test void thirteenthCallWaitsForRollingMinuteSlot() {
        AtomicLong clock = new AtomicLong();
        AtomicLong waited = new AtomicLong();
        AtomicInteger calls = new AtomicInteger();
        LLMClient fake = fake(calls, request -> LLMResponse.text("ok"));
        RateLimitedLLMClient limited = new RateLimitedLLMClient(fake, 12, clock::get, millis -> {
            waited.addAndGet(millis); clock.addAndGet(Duration.ofMillis(millis).toNanos());
        });
        DeadlineLLMClient.beginInput(System.nanoTime() + Duration.ofMinutes(2).toNanos());
        try {
            LLMRequest request = LLMRequest.chat("test", List.of(Message.user("x")));
            for (int i = 0; i < 13; i++) limited.generate(request);
            assertEquals(13, calls.get());
            assertEquals(60_000, waited.get());
        } finally { DeadlineLLMClient.endInput(); }
    }

    @Test void retries429AfterProviderDelayAndReportsWait() {
        AtomicInteger calls = new AtomicInteger();
        LLMClient fake = fake(calls, request -> {
            if (calls.get() == 1) throw new LLMException("quota", true, 429, Duration.ofMillis(40));
            return LLMResponse.text("ok");
        });
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        TracingLLMClient traced = new TracingLLMClient(fake, new java.io.PrintStream(output));
        DeadlineLLMClient bounded = new DeadlineLLMClient(traced, Duration.ofSeconds(2));
        DeadlineLLMClient.beginInput(System.nanoTime() + Duration.ofSeconds(20).toNanos());
        try {
            assertEquals("ok", bounded.generate(LLMRequest.chat("test", List.of(Message.user("x")))).content());
            assertEquals(2, calls.get());
            assertTrue(output.toString().contains("waited_ms=40"), output.toString());
        } finally { DeadlineLLMClient.endInput(); }
    }

    @Test void doesNotRetry429WhenDelayAndSafetyMarginDoNotFit() {
        AtomicInteger calls = new AtomicInteger();
        LLMClient fake = fake(calls, request -> { throw new LLMException("quota", true, 429, Duration.ofSeconds(5)); });
        DeadlineLLMClient bounded = new DeadlineLLMClient(fake, Duration.ofSeconds(1));
        DeadlineLLMClient.beginInput(System.nanoTime() + Duration.ofSeconds(10).toNanos());
        try {
            LLMException error = assertThrows(LLMException.class, () -> bounded.generate(LLMRequest.chat("test", List.of(Message.user("x")))));
            assertEquals(429, error.httpStatus());
            assertEquals(1, calls.get());
        } finally { DeadlineLLMClient.endInput(); }
    }

    private static LLMClient fake(AtomicInteger calls, java.util.function.Function<LLMRequest,LLMResponse> behavior) {
        return new LLMClient() {
            public String modelName() { return "fake"; }
            public LLMResponse generate(LLMRequest request) { calls.incrementAndGet(); return behavior.apply(request); }
        };
    }
}
