package careerpilot.ai;

import careerpilot.common.CareerPilotException;
import java.time.Duration;

/** The model provider could not be reached or returned an error. */
public class LLMException extends CareerPilotException {
    private final boolean retryable;
    private final Integer httpStatus;
    private final Duration retryDelay;

    public LLMException(String message, boolean retryable) {
        this(message, retryable, null);
    }

    public LLMException(String message, boolean retryable, Integer httpStatus) {
        this(message, retryable, httpStatus, null);
    }

    public LLMException(String message, boolean retryable, Integer httpStatus, Duration retryDelay) {
        super(message);
        this.retryable = retryable;
        this.httpStatus = httpStatus;
        this.retryDelay = retryDelay;
    }

    public boolean isRetryable() { return retryable; }
    public Integer httpStatus() { return httpStatus; }
    public Duration retryDelay() { return retryDelay; }
}
