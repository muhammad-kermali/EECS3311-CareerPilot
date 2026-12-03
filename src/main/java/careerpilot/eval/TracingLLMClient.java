package careerpilot.eval;

import careerpilot.ai.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Records one span around each actual model attempt without changing the model result. */
public final class TracingLLMClient implements LLMClient {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final LLMClient wrapped;
    public TracingLLMClient(LLMClient wrapped) { this.wrapped = wrapped; }
    @Override public String modelName() { return wrapped.modelName(); }

    @Override public LLMResponse generate(LLMRequest request) {
        EvalTrace trace = EvalTrace.current();
        if (trace == null) return wrapped.generate(request);
        Span span = trace.tracer().spanBuilder("chat " + request.purpose()).startSpan();
        span.setAttribute("gen_ai.operation.name", "chat");
        span.setAttribute("gen_ai.request.model", wrapped.modelName());
        span.setAttribute("gen_ai.input.messages", messages(request.messages()));
        try (Scope ignored = span.makeCurrent()) {
            LLMResponse response = wrapped.generate(request);
            span.setAttribute("gen_ai.output.messages", output(response));
            span.setStatus(StatusCode.OK);
            return response;
        } catch (RuntimeException e) {
            span.setStatus(StatusCode.ERROR);
            throw e;
        } finally { span.end(); }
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
