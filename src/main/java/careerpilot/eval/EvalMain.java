package careerpilot.eval;

import careerpilot.ai.*;
import careerpilot.app.*;
import careerpilot.common.CareerPilotException;
import careerpilot.storage.JsonWorkspaceRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.json.JSONObject;

/** Persistent KUMA JSON-lines process: one assistant and workspace per Java process/Case. */
public final class EvalMain {
    private static final ObjectMapper JSON = new ObjectMapper();
    private EvalMain() { }

    public static int run() {
        try {
            AppConfig config = AppConfig.load(Path.of(".env"));
            Path workspace = config.workspace();
            if (System.getenv("WORKSPACE_DIR") == null || System.getenv("WORKSPACE_DIR").isBlank()) {
                workspace = Files.createTempDirectory("careerpilot-eval-");
            }
            EvalSeed.install(workspace);
            Clock clock = Clock.systemDefaultZone();
            LLMClient raw = config.hasApiKey()
                    ? new OpenAILLMAdapter(new ProviderClient(config.baseUrl(), config.apiKey(), Duration.ofSeconds(30)), config.model())
                    : new UnconfiguredLLMClient();
            int maxCalls = 12;
            String configuredMax = System.getenv("LLM_MAX_CALLS_PER_MINUTE");
            if (configuredMax != null && !configuredMax.isBlank()) maxCalls = Integer.parseInt(configuredMax);
            LLMClient limited = new RateLimitedLLMClient(raw, maxCalls);
            LLMClient traced = new TracingLLMClient(limited);
            LLMClient bounded = new DeadlineLLMClient(traced, Duration.ofSeconds(30));
            CareerAssistantFacade facade = AppFactory.create(new JsonWorkspaceRepository(workspace, clock), bounded, clock, Duration.ofSeconds(90));
            EvalAssistant assistant = new EvalAssistant(facade, bounded, clock);
            return loop(assistant);
        } catch (Exception e) {
            System.err.println("Evaluation failed: " + safeMessage(e));
            return 1;
        }
    }

    private static int loop(EvalAssistant assistant) {
        return loop(assistant, System.in, System.out, System.err);
    }

    static int loop(EvalAssistant assistant, InputStream input, PrintStream output, PrintStream error) {
        BufferedReader in = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        PrintWriter out = new PrintWriter(new OutputStreamWriter(output, StandardCharsets.UTF_8), false);
        String line;
        try {
            while ((line = in.readLine()) != null) {
                final JSONObject request;
                try {
                    request = new JSONObject(line);
                    if (!request.has("id") || !request.has("input") || !request.has("otlp")
                            || !request.get("id").getClass().equals(String.class)
                            || !request.get("input").getClass().equals(String.class)
                            || !request.get("otlp").getClass().equals(JSONObject.class)) {
                        throw new IllegalArgumentException("expected id, input, and otlp fields");
                    }
                } catch (Exception badJson) {
                    error.println("Malformed evaluation input: expected one JSON object with id, input, and otlp.");
                    return 2;
                }

                String answer;
                boolean exported = false;
                long deadline = System.nanoTime() + Duration.ofSeconds(100).toNanos();
                DeadlineLLMClient.beginInput(deadline);
                EvalTrace trace = null;
                try { trace = EvalTrace.fromSettings(request.getJSONObject("otlp")); }
                catch (RuntimeException traceSetup) {
                    error.println("Trace setup failed for input " + request.get("id") + ": " + safeMessage(traceSetup));
                }
                try {
                    if (trace != null) trace.bind();
                    try { answer = assistant.answer(request.getString("input")); }
                    catch (CareerPilotException expected) { answer = "I couldn't complete that request: " + safeMessage(expected); }
                    catch (RuntimeException unexpected) {
                        error.println("Unexpected evaluation failure for input " + request.get("id") + ": " + safeMessage(unexpected));
                        return 1;
                    }
                    if (trace != null) {
                        try { exported = trace.requireDelivered(); }
                        catch (RuntimeException exportFailure) { error.println("Trace export was not confirmed for input " + request.get("id")); }
                    }
                } finally {
                    if (trace != null) {
                        trace.unbind();
                        try { trace.close(); } catch (RuntimeException closeFailure) { error.println("Trace shutdown failed for input " + request.get("id")); }
                    }
                    DeadlineLLMClient.endInput();
                }

                try {
                    out.println(JSON.writeValueAsString(Map.of("id", request.get("id"), "output", answer, "telemetry_export_ok", exported)));
                    out.flush();
                    if (out.checkError() || output.checkError()) { error.println("Evaluation response pipe closed."); return 1; }
                } catch (Exception serialization) {
                    error.println("Could not encode evaluation response."); return 1;
                }
            }
            return 0;
        } catch (IOException e) {
            error.println("Evaluation input failed: " + safeMessage(e)); return 1;
        }
    }
    private static String safeMessage(Exception e) { return e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage(); }
}
