package careerpilot.eval;

import static org.junit.jupiter.api.Assertions.*;

import careerpilot.ai.*;
import careerpilot.app.CareerAssistantFacade;
import careerpilot.app.ServiceSet;
import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

class EvalMainTest {
    @Test void repliesOncePerInputWithMatchingIdsAndKeepsHistory() throws Exception {
        FakeLLM llm = new FakeLLM();
        EvalAssistant assistant = assistant(llm);
        try (Receiver receiver = new Receiver()) {
            String input = line("a", "first") + line("b", "second");
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            int status = EvalMain.loop(assistant, bytes(input), new PrintStream(stdout), new PrintStream(stderr));
            assertEquals(0, status);
            String[] rows = stdout.toString(StandardCharsets.UTF_8).strip().split("\\R");
            assertEquals(2, rows.length);
            assertEquals("a", new JSONObject(rows[0]).getString("id"));
            assertEquals("b", new JSONObject(rows[1]).getString("id"));
            assertEquals("answer-1", new JSONObject(rows[0]).getString("output"));
            assertEquals("answer-2", new JSONObject(rows[1]).getString("output"));
            assertTrue(llm.secondSawFirstInput);
            assertEquals("", stderr.toString(StandardCharsets.UTF_8));
        }
    }

    @Test void malformedLineWritesOnlyDiagnosticToStderrAndExitsNonzero() throws Exception {
        FakeLLM llm = new FakeLLM();
        EvalAssistant assistant = assistant(llm);
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int status = EvalMain.loop(assistant, bytes("{bad json}\n"), new PrintStream(stdout), new PrintStream(stderr));
        assertEquals(2, status);
        assertEquals("", stdout.toString(StandardCharsets.UTF_8));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("Malformed evaluation input"));
        assertEquals(0, llm.calls);
    }

    @Test void normalModelErrorReturnsMatchingIdAndContinues() throws Exception {
        FakeLLM llm = new FakeLLM(); llm.failFirst = true;
        EvalAssistant assistant = assistant(llm);
        try (Receiver receiver = new Receiver()) {
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            int status = EvalMain.loop(assistant, bytes(line("x", "first") + line("y", "second")), new PrintStream(stdout), new PrintStream(stderr));
            assertEquals(0, status);
            String[] rows = stdout.toString(StandardCharsets.UTF_8).strip().split("\\R");
            assertEquals(2, rows.length);
            assertEquals("x", new JSONObject(rows[0]).getString("id"));
            assertTrue(new JSONObject(rows[0]).getString("output").contains("model unavailable"));
            assertEquals("y", new JSONObject(rows[1]).getString("id"));
        }
    }

    @Test void traceSetupFailureStillAnswersWithoutClaimingExport() throws Exception {
        FakeLLM llm = new FakeLLM();
        EvalAssistant assistant = assistant(llm);
        String request = new JSONObject().put("id", "no-trace").put("input", "hello").put("otlp", new JSONObject()).toString() + "\n";
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int status = EvalMain.loop(assistant, bytes(request), new PrintStream(stdout), new PrintStream(stderr));
        assertEquals(0, status);
        JSONObject response = new JSONObject(stdout.toString(StandardCharsets.UTF_8).strip());
        assertEquals("no-trace", response.getString("id"));
        assertEquals("answer-1", response.getString("output"));
        assertFalse(response.getBoolean("telemetry_export_ok"));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("Trace setup failed"));
        assertFalse(stderr.toString(StandardCharsets.UTF_8).contains("Unexpected evaluation failure"));
    }

    @Test void unexpectedAssistantExceptionExitsOneWithoutMisreportingTraceSetup() throws Exception {
        FakeLLM llm = new FakeLLM(); llm.crashFirst = true;
        EvalAssistant assistant = assistant(llm);
        String request = new JSONObject().put("id", "crash").put("input", "hello").put("otlp", new JSONObject()).toString() + "\n";
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int status = EvalMain.loop(assistant, bytes(request), new PrintStream(stdout), new PrintStream(stderr));
        assertEquals(1, status);
        assertEquals("", stdout.toString(StandardCharsets.UTF_8));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("Trace setup failed"));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("Unexpected evaluation failure"));
        assertFalse(stderr.toString(StandardCharsets.UTF_8).contains("telemetry settings were invalid"));
    }

    private static EvalAssistant assistant(FakeLLM llm) {
        return new EvalAssistant(new CareerAssistantFacade(new ServiceSet(null,null,null,null,null,null,null,null), "fake"), llm);
    }
    private static ByteArrayInputStream bytes(String s) { return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8)); }
    private static String line(String id, String input) {
        return new JSONObject().put("id", id).put("input", input).put("otlp", new JSONObject()
                .put("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", Receiver.endpoint)
                .put("OTEL_EXPORTER_OTLP_TRACES_PROTOCOL", "http/protobuf")
                .put("OTEL_EXPORTER_OTLP_TRACES_HEADERS", "Authorization=Bearer test")).toString() + "\n";
    }

    private static final class FakeLLM implements LLMClient {
        int calls; boolean secondSawFirstInput; boolean failFirst; boolean crashFirst;
        public String modelName() { return "fake-model"; }
        public LLMResponse generate(LLMRequest request) {
            calls++;
            if (crashFirst && calls == 1) throw new IllegalStateException("unexpected fake crash");
            String latest = request.messages().get(request.messages().size()-1).content();
            if (calls == 2) secondSawFirstInput = request.messages().stream().anyMatch(m -> "user".equals(m.role()) && "first".equals(m.content()));
            if (failFirst && calls == 1) throw new LLMException("model unavailable", false);
            return LLMResponse.text(latest.equals("second") ? "answer-2" : "answer-1");
        }
    }

    private static final class Receiver implements AutoCloseable {
        static String endpoint;
        private final HttpServer server;
        Receiver() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/traces", exchange -> { exchange.getRequestBody().readAllBytes(); exchange.sendResponseHeaders(200, -1); exchange.close(); });
            server.start(); endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/traces";
        }
        public void close() { server.stop(0); }
    }
}
