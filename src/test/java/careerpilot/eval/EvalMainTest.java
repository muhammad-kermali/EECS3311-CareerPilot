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
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test void malformedProtocolEnvelopeIsRejectedBeforeCallingTheAssistant() {
        FakeLLM llm = new FakeLLM();
        EvalAssistant assistant = assistant(llm);
        for (String invalid : List.of("{\"input\":\"hello\",\"otlp\":{}}", "{\"id\":7,\"input\":\"hello\",\"otlp\":{}}", "{\"id\":\"x\",\"input\":\"hello\",\"otlp\":[]}")) {
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            int status = EvalMain.loop(assistant, bytes(invalid + "\n"), new PrintStream(stdout), new PrintStream(stderr));
            assertEquals(2, status);
            assertEquals("", stdout.toString(StandardCharsets.UTF_8));
            assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("Malformed evaluation input"));
        }
        assertEquals(0, llm.calls);
    }

    @Test void inputReadFailureIsReportedAndReturnsNonzero() {
        FakeLLM llm = new FakeLLM();
        EvalAssistant assistant = assistant(llm);
        InputStream broken = new InputStream() {
            @Override public int read() throws IOException { throw new IOException("input pipe broke"); }
        };
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int status = EvalMain.loop(assistant, broken, new PrintStream(stdout), new PrintStream(stderr));
        assertEquals(1, status);
        assertEquals("", stdout.toString(StandardCharsets.UTF_8));
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("Evaluation input failed: input pipe broke"));
        assertEquals(0, llm.calls);
    }

    @Test void closedOutputPipeReturnsNonzero() {
        EvalAssistant assistant = assistant(new FakeLLM());
        PrintStream closed = new PrintStream(new ByteArrayOutputStream()) {
            @Override public boolean checkError() { return true; }
        };
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int status = EvalMain.loop(assistant, bytes("{\"id\":\"pipe\",\"input\":\"hello\",\"otlp\":{}}\n"),
                closed, new PrintStream(stderr));
        assertEquals(1, status);
        assertTrue(stderr.toString(StandardCharsets.UTF_8).contains("response pipe closed"));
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

    @Test void timedOutModelAttemptsEndAndExportSpansBeforeTimeoutReply() throws Exception {
        ByteArrayOutputStream diagnosticBytes = new ByteArrayOutputStream();
        PrintStream diagnostics = new PrintStream(diagnosticBytes, true, StandardCharsets.UTF_8);
        HangingLLM hanging = new HangingLLM();
        LLMClient bounded = new DeadlineLLMClient(new TracingLLMClient(hanging, diagnostics), Duration.ofMillis(80));
        EvalAssistant assistant = assistant(new CareerAssistantFacade(new ServiceSet(null,null,null,null,null,null,null,null), "fake"), bounded);
        try (Receiver receiver = new Receiver()) {
            String request = line("timeout", "PRIVATE_PROMPT_MARKER");
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            long started = System.nanoTime();
            int status = EvalMain.loop(assistant, bytes(request), new PrintStream(stdout), new PrintStream(stderr));
            long elapsedMillis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertEquals(0, status);
            assertTrue(elapsedMillis < 2_000, "the bounded fake request should return promptly");
            JSONObject response = new JSONObject(stdout.toString(StandardCharsets.UTF_8).strip());
            assertTrue(response.getString("output").contains("timed out"));
            assertTrue(response.getBoolean("telemetry_export_ok"));
            assertEquals(2, hanging.calls.get(), "one retry is allowed when enough input time remains");
            assertTrue(receiver.exportCount.get() >= 3, "both model attempts and the invoke_agent turn span must be exported before the reply");
            String diag = diagnosticBytes.toString(StandardCharsets.UTF_8);
            assertEquals(2, diag.lines().count());
            assertTrue(diag.contains("purpose=eval.assistant"));
            assertTrue(diag.contains("duration_ms="));
            assertTrue(diag.contains("outcome=ERROR error_type=LLMException"));
            assertFalse(diag.contains("PRIVATE_PROMPT_MARKER"));
        }
    }

    private static EvalAssistant assistant(FakeLLM llm) {
        return new EvalAssistant(new CareerAssistantFacade(new ServiceSet(null,null,null,null,null,null,null,null), "fake"), llm);
    }
    private static EvalAssistant assistant(CareerAssistantFacade facade, LLMClient llm) { return new EvalAssistant(facade, llm); }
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

    private static final class HangingLLM implements LLMClient {
        final AtomicInteger calls = new AtomicInteger();
        public String modelName() { return "fake-hanging-model"; }
        public LLMResponse generate(LLMRequest request) {
            calls.incrementAndGet();
            long wait = Math.max(1, request.timeout().toMillis()) + 20;
            try { Thread.sleep(wait); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            throw new LLMException("The AI service timed out after " + request.timeout().toMillis() + " milliseconds", true);
        }
    }

    private static final class Receiver implements AutoCloseable {
        static String endpoint;
        private final HttpServer server;
        final AtomicInteger exportCount = new AtomicInteger();
        Receiver() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v1/traces", exchange -> { exchange.getRequestBody().readAllBytes(); exportCount.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close(); });
            server.start(); endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/traces";
        }
        public void close() { server.stop(0); }
    }
}
