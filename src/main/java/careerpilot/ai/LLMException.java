package careerpilot.ai;

import careerpilot.common.CareerPilotException;

/** The model provider could not be reached or returned an error. */
public class LLMException extends CareerPilotException {
    private final boolean retryable;
    private final Integer httpStatus;

    public LLMException(String message, boolean retryable) {
        this(message, retryable, null);
    }

    public LLMException(String message, boolean retryable, Integer httpStatus) {
        super(message);
        this.retryable = retryable;
        this.httpStatus = httpStatus;
    }

    public boolean isRetryable() { return retryable; }
    public Integer httpStatus() { return httpStatus; }
}
