package careerpilot.eval;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import java.time.Duration;
import java.util.Collection;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Owns and verifies the OTLP trace export for one KUMA input. */
public final class EvalTrace implements AutoCloseable {
    private static final InheritableThreadLocal<EvalTrace> CURRENT = new InheritableThreadLocal<>();
    private final CheckedExporter exporter;
    private final SdkTracerProvider provider;
    private final SdkLoggerProvider logs;
    private final OpenTelemetry telemetry;

    private EvalTrace(JSONObject settings) {
        String endpoint = settings.getString("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT");
        String protocol = settings.getString("OTEL_EXPORTER_OTLP_TRACES_PROTOCOL");
        String headers = settings.getString("OTEL_EXPORTER_OTLP_TRACES_HEADERS");
        String prefix = "Authorization=";
        if (!protocol.equals("http/protobuf") || !headers.startsWith(prefix + "Bearer ")) throw new IllegalArgumentException("Invalid KUMA OTLP trace settings");
        SpanExporter delegate = OtlpHttpSpanExporter.builder().setEndpoint(endpoint)
                .addHeader("Authorization", headers.substring(prefix.length())).setTimeout(Duration.ofSeconds(3)).build();
        exporter = new CheckedExporter(delegate);
        provider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(exporter)).build();
        logs = SdkLoggerProvider.builder().build();
        telemetry = OpenTelemetrySdk.builder().setTracerProvider(provider).setLoggerProvider(logs).build();
    }

    public static EvalTrace fromSettings(JSONObject settings) { return new EvalTrace(settings); }
    public static EvalTrace current() { return CURRENT.get(); }
    public void bind() { CURRENT.set(this); }
    public void unbind() { CURRENT.remove(); }
    public Tracer tracer() { return telemetry.getTracer("careerpilot.eval"); }
    public Span toolSpan(String name, String arguments) {
        Span s = tracer().spanBuilder("execute_tool " + name).startSpan();
        s.setAttribute("gen_ai.operation.name", "execute_tool");
        s.setAttribute("gen_ai.tool.name", name);
        s.setAttribute("gen_ai.tool.call.arguments", arguments == null ? "{}" : arguments);
        return s;
    }

    public boolean requireDelivered() {
        boolean flushed = provider.forceFlush().join(4, TimeUnit.SECONDS).isSuccess();
        boolean delivered = !exporter.results.isEmpty() && CompletableResultCode.ofAll(exporter.results).join(4, TimeUnit.SECONDS).isSuccess();
        return flushed && delivered;
    }

    @Override public void close() { provider.close(); logs.close(); }

    private static final class CheckedExporter implements SpanExporter {
        private final SpanExporter delegate;
        private final Collection<CompletableResultCode> results = new ConcurrentLinkedQueue<>();
        CheckedExporter(SpanExporter delegate) { this.delegate = delegate; }
        @Override public CompletableResultCode export(Collection<SpanData> spans) { CompletableResultCode r = delegate.export(spans); results.add(r); return r; }
        @Override public CompletableResultCode flush() { return delegate.flush(); }
        @Override public CompletableResultCode shutdown() { return delegate.shutdown(); }
    }
}
