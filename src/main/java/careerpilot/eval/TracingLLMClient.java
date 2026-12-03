package careerpilot.eval;

import careerpilot.ai.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import java.io.PrintStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Records one span around each actual model attempt without changing the model result. */
public final class TracingLLMClient implements LLMClient {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final LLMClient wrapped;
    private final PrintStream diagnostics;
    public TracingLLMClient(LLMClient wrapped) { this(wrapped, System.err); }
    public TracingLLMClient(LLMClient wrapped, PrintStream diagnostics) { this.wrapped = wrapped; this.diagnostics = diagnostics; }
    @Override public String modelName() { return wrapped.modelName(); }

    @Override public LLMResponse generate(LLMRequest request) {
        EvalTrace trace = EvalTrace.current();
        Span span = trace == null ? null : trace.tracer().spanBuilder("chat " + request.purpose()).startSpan();
        if (span != null) {
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.request.model", wrapped.modelName());
            span.setAttribute("gen_ai.input.messages", messages(request.messages()));
        }
        long start = System.nanoTime();
        String outcome = "OK";
        try (Scope ignored = span == null ? null : span.makeCurrent()) {
            LLMResponse response = wrapped.generate(request);
            if (span != null) { span.setAttribute("gen_ai.output.messages", output(response)); span.setStatus(StatusCode.OK); }
            return response;
        } catch (RuntimeException e) {
            String description = errorDescription(e, request);
            outcome = "ERROR error_type=" + e.getClass().getSimpleName()
                    + (e instanceof LLMException le && le.httpStatus() != null ? " http_status=" + le.httpStatus() : "")
                    + (e instanceof LLMException ? " message=\"" + oneLine(description) + "\"" : "");
            if (span != null) {
                span.setAttribute("error.type", e.getClass().getSimpleName());
                span.setStatus(StatusCode.ERROR, description);
                span.recordException(new RuntimeException(description));
            }
            throw e;
        } finally {
            long elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();
            diagnostics.println("LLM attempt purpose=" + oneLine(request.purpose()) + " duration_ms=" + elapsed + " waited_ms=" + EvalWaits.take() + " outcome=" + outcome);
            if (span != null) span.end();
        }
    }

    private static String errorDescription(RuntimeException error, LLMRequest request) {
        if (!(error instanceof LLMException)) return error.getClass().getSimpleName();
        String text = error.getMessage() == null ? "LLM call failed" : error.getMessage();
        for (Message message : request.messages()) {
            if (message.content() != null && !message.content().isEmpty()) text = text.replace(message.content(), "[message redacted]");
        }
        return oneLine(text);
    }

    private static String oneLine(String value) {
        if (value == null) return "";
        String clean = value.replaceAll("[\\r\\n\\t]", " ").replaceAll("\\s{2,}", " ").trim();
        return clean.length() > 300 ? clean.substring(0, 300) + "..." : clean;
    }

    private static String messages(List<Message> messages) {
        List<Map<String,Object>> out = new ArrayList<>();
        for (Message m : messages) {
            Map<String,Object> row = new LinkedHashMap<>(); row.put("role", m.role());
            if (m.content() != null) row.put("content", m.content());
            if (!m.toolCalls().isEmpty()) row.put("tool_calls", calls(m.toolCalls()));
            if (m.toolCallId() != null) row.put("tool_call_id", m.toolCallId());
            out.add(row);
        }
        return encode(out);
    }
    private static String output(LLMResponse r) {
        Map<String,Object> row = new LinkedHashMap<>(); row.put("role", "assistant");
        if (r.content() != null) row.put("content", r.content());
        if (!r.toolCalls().isEmpty()) row.put("tool_calls", calls(r.toolCalls()));
        return encode(List.of(row));
    }
    private static List<Map<String,Object>> calls(List<ToolCall> calls) {
        List<Map<String,Object>> out = new ArrayList<>();
        for (ToolCall c : calls) {
            Map<String,Object> fn = Map.of("name", c.name(), "arguments", c.argumentsJson() == null ? "{}" : c.argumentsJson());
            out.add(Map.of("id", c.id(), "type", "function", "function", fn));
        }
        return out;
    }
    private static String encode(Object o) { try { return JSON.writeValueAsString(o); } catch (Exception e) { return "[]"; } }
}
