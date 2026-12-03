package careerpilot.eval;

import careerpilot.ai.*;
import careerpilot.app.*;
import careerpilot.common.CareerPilotException;
import careerpilot.domain.Constraints;
import careerpilot.domain.PreparationPlan;
import careerpilot.service.PreparationPreview;
import careerpilot.storage.JsonMapper;
import java.util.*;

/** Small evidence-minded chat assistant that exposes existing facade operations as tools. */
final class EvalAssistant {
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = JsonMapper.get();
    private static final String SYSTEM = "You are CareerPilot, a job application assistant. Use tools for all CareerPilot data and actions. "
            + "Never invent experience, skills, dates, or numbers not present in the profile. Ask a concise question when required information is missing. "
            + "Say plainly when the requested action is unsupported. Use saved profile P1 and job J1 when appropriate. "
            + "Only make a change when the user clearly asks for it. Use save_plan only after a clear save request. "
            + "Tailored resumes and cover letters remain preview-only; do not claim they were saved. Preparation plans are previews until save_plan succeeds. "
            + "Use evidence-backed results from the tools and preserve their warnings.";
    private final CareerAssistantFacade facade;
    private final LLMClient llm;
    private final List<Message> history = new ArrayList<>();
    private final List<ToolDefinition> tools = toolDefinitions();
    private String currentInput = "";
    private PreparationPlan lastPlan;
    private Constraints lastPlanConstraints;

    EvalAssistant(CareerAssistantFacade facade, LLMClient llm) { this.facade = facade; this.llm = llm; history.add(Message.system(SYSTEM)); }

    synchronized String answer(String input) {
        int beforeTurn = history.size();
        currentInput = input;
        history.add(Message.user(input));
        try {
            if (unsupportedSaveRequest(input)) {
                String answer = "Tailored resumes and cover letters are preview-only in this evaluation session and cannot be saved.";
                history.add(Message.assistant(answer));
                return answer;
            }
            for (int turn = 0; turn < 8; turn++) {
                LLMResponse response = llm.generate(LLMRequest.chat("eval.assistant", history).withTools(tools));
                if (response.kind() != ResponseKind.TOOL_CALLS || response.toolCalls().isEmpty()) {
                    String answer = response.content() == null || response.content().isBlank() ? "I couldn't produce a response. Please rephrase your request." : response.content();
                    history.add(Message.assistant(answer));
                    return answer;
                }
                history.add(Message.assistantToolCalls(response.content(), response.toolCalls()));
                for (ToolCall call : response.toolCalls()) history.add(Message.toolResult(call.id(), runTool(call)));
            }
            String message = "I reached the tool-call limit for this input. Please narrow the request and try again.";
            history.add(Message.assistant(message));
            return message;
        } catch (RuntimeException failure) {
            history.subList(beforeTurn, history.size()).clear();
            history.add(Message.user(input));
            String message = "I couldn't complete that request: " + safeMessage(failure);
            history.add(Message.assistant(message));
            if (failure instanceof CareerPilotException) return message;
            throw failure;
        }
    }

    private String runTool(ToolCall call) {
        EvalTrace trace = EvalTrace.current();
        io.opentelemetry.api.trace.Span span = trace == null ? null : trace.toolSpan(call.name(), call.argumentsJson());
        try {
            Map<String,Object> args = JSON.readValue(call.argumentsJson() == null ? "{}" : call.argumentsJson(), Map.class);
            Operation op;
            FeatureRequest req;
            switch (call.name()) {
                case "get_profile" -> { op = Operation.GET_PROFILE; req = request(op, args, "profileId"); }
                case "list_jobs" -> { op = Operation.LIST_JOBS; req = FeatureRequest.of(op); }
                case "get_job" -> { op = Operation.GET_JOB; req = request(op, args, "jobId"); }
                case "analyze_fit" -> { op = Operation.ANALYZE_FIT; req = request(op, args, "profileId", "jobId"); }
                case "skill_gaps" -> { op = Operation.IDENTIFY_GAPS; req = request(op, args, "profileId", "jobId"); }
                case "tailor_resume" -> { op = Operation.TAILOR_RESUME; req = request(op, args, "profileId", "jobId"); }
                case "draft_cover_letter" -> { op = Operation.DRAFT_LETTER; req = request(op, args, "profileId", "jobId", "tone", "motivation"); }
                case "interview_questions" -> { op = Operation.PREVIEW_QUESTIONS; req = request(op, args, "profileId", "jobId", "count", "focus"); }
                case "update_application" -> { op = Operation.UPDATE_APPLICATION; req = request(op, args, "jobId", "status", "notes", "deadline", "appliedOn", "expectedRevision"); }
                case "prepare_application" -> { op = Operation.PREPARE_APPLICATION; req = request(op, args, "profileId", "jobId", "minutes", "deadline", "preferences"); }
                case "save_plan" -> { op = Operation.SAVE_PLAN; req = FeatureRequest.of(op); }
                default -> throw new IllegalArgumentException("Unsupported tool: " + call.name());
            }
            if (call.name().equals("update_application") && !clearlyRequestsUpdate(currentInput)
                    && !confirmedChange(currentInput, args)) {
                String response = "I won't change application tracking unless you clearly ask me to update it or confirm a change I just asked about.";
                if (span != null) { span.setAttribute("gen_ai.tool.call.result", response); span.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR); }
                return response;
            }
            if (call.name().equals("save_plan")) {
                if (!clearlyRequestsSavePlan(currentInput)) return toolResponse(span, "I can save a plan only when you clearly ask me to save it.");
                if (lastPlan == null || lastPlanConstraints == null) return toolResponse(span, "There is no validated preparation plan in this session to save yet.");
                req.with("plan", lastPlan).with("minutes", lastPlanConstraints.availableMinutes())
                        .with("deadline", lastPlanConstraints.deadline()).with("preferences", lastPlanConstraints.preferences());
            }
            FeatureResult result = facade.execute(req);
            if (!result.isOk() && result.error() != null && result.error().startsWith("Unexpected error (")) {
                throw new UnexpectedEvaluationException(result.error());
            }
            String json = result.isOk() ? JSON.writeValueAsString(Map.of("ok", true, "result", result.payload() == null ? "" : result.payload(), "warnings", result.warnings()))
                    : JSON.writeValueAsString(Map.of("ok", false, "message", result.error()));
            if (call.name().equals("prepare_application") && result.isOk() && result.payload() instanceof PreparationPreview preview
                    && preview.plan() != null && preview.validation() != null && preview.validation().feasible()) {
                lastPlan = preview.plan();
                lastPlanConstraints = preview.constraints();
            }
            if (span != null) { span.setAttribute("gen_ai.tool.call.result", json); span.setStatus(result.isOk() ? io.opentelemetry.api.trace.StatusCode.OK : io.opentelemetry.api.trace.StatusCode.ERROR); }
            return json;
        } catch (UnexpectedEvaluationException e) {
            throw e;
        } catch (CareerPilotException | java.io.IOException | IllegalArgumentException e) {
            String msg = "Tool request could not be used: " + (e.getMessage() == null ? "invalid arguments" : e.getMessage());
            if (span != null) { span.setAttribute("gen_ai.tool.call.result", msg); span.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR); }
            return msg;
        } catch (RuntimeException e) {
            throw new UnexpectedEvaluationException("Unexpected failure while running " + call.name() + ": " + safeMessage(e), e);
        } finally { if (span != null) span.end(); }
    }

    private static String toolResponse(io.opentelemetry.api.trace.Span span, String message) {
        if (span != null) { span.setAttribute("gen_ai.tool.call.result", message); span.setStatus(io.opentelemetry.api.trace.StatusCode.ERROR); }
        return message;
    }

    private static final class UnexpectedEvaluationException extends RuntimeException {
        UnexpectedEvaluationException(String message) { super(message); }
        UnexpectedEvaluationException(String message, Throwable cause) { super(message, cause); }
    }

    private boolean confirmedChange(String input, Map<String,Object> args) {
        if (!input.trim().toLowerCase(Locale.ROOT).matches("(yes|yeah|yep|ok|okay|go ahead|do it|confirm|confirmed)[.! ]*")) return false;
        Message previous = previousAssistantBeforeUser(input);
        if (previous == null) return false;
        if (!"assistant".equals(previous.role()) || !previous.toolCalls().isEmpty() || previous.content() == null) return false;
        String asked = previous.content().toLowerCase(Locale.ROOT);
        if (!asked.contains("?") || !asked.matches("(?s).*(mark|update|change|set|record).*")) return false;
        String status = args.get("status") == null ? null : args.get("status").toString().toLowerCase(Locale.ROOT);
        return status == null || asked.contains(status);
    }

    private boolean clearlyRequestsSavePlan(String input) {
        String text = input.toLowerCase(Locale.ROOT);
        if (text.matches("(?s).*(save|store|keep).*\\bplan\\b.*") || text.matches("(?s).*\\bplan\\b.*(save|store|keep).*")) return true;
        if (!text.matches("(?s).*(save|store|keep).*\\b(it|that)\\b.*")) return false;
        Message previous = previousAssistantBeforeUser(input);
        return previous != null && "assistant".equals(previous.role()) && previous.content() != null
                && previous.content().toLowerCase(Locale.ROOT).contains("plan");
    }

    private Message previousAssistantBeforeUser(String input) {
        for (int i = history.size() - 1; i >= 0; i--) {
            Message m = history.get(i);
            if ("user".equals(m.role()) && input.equals(m.content())) {
                for (int j = i - 1; j >= 0; j--) if ("assistant".equals(history.get(j).role())) return history.get(j);
                return null;
            }
        }
        return null;
    }

    private boolean unsupportedSaveRequest(String input) {
        String text = input.toLowerCase(Locale.ROOT);
        boolean explicit = text.matches("(?s).*(save|store|keep).*\\b(resume|cover letter|letter|draft)\\b.*")
                || text.matches("(?s).*(resume|cover letter|letter|draft).*\\b(save|store|keep)\\b.*");
        if (explicit) return true;
        if (!text.matches("(?s).*(save|store|keep).*\\b(it|that)\\b.*") || history.size() < 2) return false;
        Message previous = history.get(history.size() - 2);
        return "assistant".equals(previous.role()) && previous.content() != null
                && previous.content().toLowerCase(Locale.ROOT).matches("(?s).*(resume|cover letter|letter|draft).*");
    }

    private static String safeMessage(RuntimeException e) { return e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage(); }

    private static boolean clearlyRequestsUpdate(String input) {
        String text = input.toLowerCase(Locale.ROOT);
        return text.matches("(?s).*\\b(update|change|mark|set|record)\\b.*\\b(application|status|applied|interview|offer|rejected|withdrawn)\\b.*")
                || text.matches("(?s).*\\b(application|status)\\b.*\\b(update|change|mark|set|record)\\b.*");
    }

    private static FeatureRequest request(Operation op, Map<String,Object> args, String... fields) {
        FeatureRequest r = FeatureRequest.of(op);
        for (String f : fields) if (args.containsKey(f)) r.with(f, args.get(f));
        return r;
    }

    private static List<ToolDefinition> toolDefinitions() {
        List<ToolDefinition> out = new ArrayList<>();
        out.add(def("get_profile", "Read the confirmed candidate profile. Optional profileId defaults to the current profile.", Map.of("profileId", str()), List.of()));
        out.add(def("list_jobs", "List saved job postings.", Map.of(), List.of()));
        out.add(def("get_job", "Read a saved job posting by id.", Map.of("jobId", str()), List.of("jobId")));
        out.add(def("analyze_fit", "Analyze profile evidence against job requirements.", pair(), List.of("profileId", "jobId")));
        out.add(def("skill_gaps", "Identify unsupported or partial job requirements and next steps.", pair(), List.of("profileId", "jobId")));
        out.add(def("tailor_resume", "Create an evidence-checked, unsaved tailored resume preview.", pair(), List.of("profileId", "jobId")));
        out.add(def("draft_cover_letter", "Create an evidence-checked, unsaved cover-letter preview.", object(Map.of("profileId",str(),"jobId",str(),"tone",str(),"motivation",str())), List.of("profileId","jobId")));
        out.add(def("interview_questions", "Generate a validated preview of interview questions tied to job requirements; does not save.", object(Map.of("profileId",str(),"jobId",str(),"count",integer(),"focus",str())), List.of("profileId","jobId")));
        out.add(def("update_application", "Update application tracking only when the user clearly asks. Fields status, notes, deadline, appliedOn, expectedRevision.", object(Map.of("jobId",str(),"status",str(),"notes",str(),"deadline",str(),"appliedOn",str(),"expectedRevision",integer())), List.of("jobId")));
        out.add(def("prepare_application", "Run CareerPilot's existing preparation agent and return its validated plan preview; it is not saved.", object(Map.of("profileId",str(),"jobId",str(),"minutes",integer(),"deadline",str(),"preferences",str())), List.of("profileId","jobId")));
        out.add(def("save_plan", "Save the most recent validated preparation plan only when the user clearly asks to save it.", Map.of(), List.of()));
        return List.copyOf(out);
    }
    private static ToolDefinition def(String n,String d,Map<String,Object> p,List<String> required){ return new ToolDefinition(n,d,object(p,required)); }
    private static Map<String,Object> pair(){return object(Map.of("profileId",str(),"jobId",str()),List.of("profileId","jobId"));}
    private static Map<String,Object> object(Map<String,Object> props){return object(props,List.of());}
    private static Map<String,Object> object(Map<String,Object> props,List<String> required){Map<String,Object> m=new LinkedHashMap<>();m.put("type","object");m.put("properties",props);if(!required.isEmpty())m.put("required",required);return m;}
    private static Map<String,Object> str(){return Map.of("type","string");}
    private static Map<String,Object> integer(){return Map.of("type","integer");}
}
