package careerpilot.eval;

import static org.junit.jupiter.api.Assertions.*;

import careerpilot.ai.*;
import careerpilot.app.*;
import careerpilot.domain.*;
import careerpilot.ai.ToolDefinition;
import careerpilot.storage.JsonWorkspaceRepository;
import java.nio.file.Files;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;

class EvalAssistantTest {
    @Test void everyToolHasOneValidObjectSchema() {
        for (ToolDefinition tool : EvalAssistant.toolDefinitions()) {
            Map<String,Object> schema = tool.parametersSchema();
            assertEquals("object", schema.get("type"), tool.name());
            assertInstanceOf(Map.class, schema.get("properties"), tool.name());
            Map<?,?> properties = (Map<?,?>) schema.get("properties");
            for (Map.Entry<?,?> property : properties.entrySet()) {
                assertInstanceOf(Map.class, property.getValue(), tool.name() + "." + property.getKey());
                assertTrue(((Map<?,?>) property.getValue()).containsKey("type"), tool.name() + "." + property.getKey());
            }
            Object required = schema.get("required");
            if (required != null) {
                assertInstanceOf(List.class, required, tool.name());
                for (Object name : (List<?>) required) assertTrue(properties.containsKey(name), tool.name() + " requires " + name);
            }
        }
    }

    @Test void failedTurnRollsBackIncompleteToolMessagesBeforeNextInput() throws Exception {
        ScriptLLM llm = new ScriptLLM();
        llm.eval.add(LLMResponse.tools(List.of(new ToolCall("bad1", "unknown_tool", "{}"))));
        llm.eval.add(LLMResponse.text("recovered"));
        llm.failAt = 2;
        EvalAssistant assistant = assistant(tempFacade(llm), llm);
        String failure = assistant.answer("first turn");
        assertTrue(failure.contains("scripted model failure"));
        assertEquals("recovered", assistant.answer("second turn"));
        List<Message> historyOnSecond = llm.captured.get(llm.captured.size() - 1);
        assertTrue(historyOnSecond.stream().anyMatch(m -> "user".equals(m.role()) && "first turn".equals(m.content())));
        assertTrue(historyOnSecond.stream().anyMatch(m -> "assistant".equals(m.role()) && m.content().contains("scripted model failure")));
        assertFalse(historyOnSecond.stream().anyMatch(m -> "assistant".equals(m.role()) && !m.toolCalls().isEmpty()));
    }

    @Test void yesConfirmsAChangeTheAssistantJustAskedAboutButBareYesDoesNot() throws Exception {
        var repo = seededRepository();
        ScriptLLM llm = new ScriptLLM();
        llm.eval.add(LLMResponse.text("Should I mark it as applied?"));
        llm.eval.add(tool("update_application", "{\"jobId\":\"J1\",\"status\":\"applied\"}"));
        llm.eval.add(LLMResponse.text("Marked as applied."));
        EvalAssistant assistant = assistant(AppFactory.create(repo, llm, Clock.systemUTC()), llm);
        assistant.answer("What should I do with this application?");
        assistant.answer("yes");
        assertEquals(ApplicationStatus.APPLIED, repo.list(ApplicationRecord.class, null).get(0).getStatus());

        var otherRepo = seededRepository();
        ScriptLLM other = new ScriptLLM();
        other.eval.add(tool("update_application", "{\"jobId\":\"J1\",\"status\":\"applied\"}"));
        other.eval.add(LLMResponse.text("I left the application unchanged."));
        assistant(AppFactory.create(otherRepo, other, Clock.systemUTC()), other).answer("yes");
        assertTrue(otherRepo.list(ApplicationRecord.class, null).isEmpty());
        assertTrue(other.captured.get(1).get(other.captured.get(1).size()-1).content().contains("won't change"));
    }

    @Test void savesOnlyMostRecentValidatedPlanAndExplainsWhenNoPlanExists() throws Exception {
        var repo = seededRepository();
        ScriptLLM llm = new ScriptLLM();
        llm.eval.add(tool("prepare_application", "{\"profileId\":\"P1\",\"jobId\":\"J1\",\"minutes\":120}"));
        llm.agentReply = LLMResponse.text("{\"status\":\"PLAN\",\"summary\":\"Prepare the application\",\"tasks\":[{\"id\":\"T1\",\"description\":\"Review the API experience\",\"minutes\":30,\"dependsOn\":[]}]}");
        llm.eval.add(tool("save_plan", "{}"));
        llm.eval.add(LLMResponse.text("Saved the validated plan."));
        assistant(AppFactory.create(repo, llm, Clock.systemUTC()), llm).answer("Prepare and save a plan for this job.");
        List<PreparationPlan> saved = repo.list(PreparationPlan.class, null);
        assertEquals(1, saved.size());
        assertTrue(saved.get(0).isReviewed());

        var emptyRepo = seededRepository();
        ScriptLLM noPlan = new ScriptLLM();
        noPlan.eval.add(tool("save_plan", "{}"));
        noPlan.eval.add(LLMResponse.text("There is no plan to save yet."));
        assistant(AppFactory.create(emptyRepo, noPlan, Clock.systemUTC()), noPlan).answer("Please save the plan.");
        assertTrue(emptyRepo.list(PreparationPlan.class, null).isEmpty());
        assertTrue(noPlan.captured.get(1).get(noPlan.captured.get(1).size()-1).content().contains("There is no validated preparation plan"));
    }

    @Test void preparationIgnoresModelInventedDeadlineAndUsesSavedJobDeadline() throws Exception {
        var repo = seededRepository();
        ScriptLLM llm = new ScriptLLM();
        llm.eval.add(tool("prepare_application", "{\"profileId\":\"P1\",\"jobId\":\"J1\",\"minutes\":120,\"deadline\":\"2026-12-31\",\"preferences\":\"avoid cloud topics\"}"));
        llm.agentReply = LLMResponse.text("{\"status\":\"PLAN\",\"summary\":\"Prepare the application\",\"tasks\":[{\"id\":\"T1\",\"description\":\"Review the API experience\",\"minutes\":30,\"dependsOn\":[]}]}");
        llm.eval.add(tool("save_plan", "{}"));
        llm.eval.add(LLMResponse.text("Saved the plan."));

        assistant(AppFactory.create(repo, llm, Clock.systemUTC()), llm)
                .answer("Make me a plan for that job with 120 minutes, then save it");

        PreparationPlan saved = repo.list(PreparationPlan.class, null).get(0);
        assertEquals(java.time.LocalDate.of(2027, 1, 31), saved.getDeadline());
        assertEquals(120, saved.getAvailableMinutes());
    }

    @Test void saveRequestsForResumeOrLetterAreAnsweredAsPreviewOnly() throws Exception {
        ScriptLLM llm = new ScriptLLM();
        EvalAssistant assistant = assistant(tempFacade(llm), llm);
        String answer = assistant.answer("Please save the tailored resume.");
        assertTrue(answer.contains("preview-only"));
        assertEquals(0, llm.calls);
    }

    @Test void profileToolResultDoesNotExposeEmailOrPhone() throws Exception {
        var repo = seededRepository();
        ScriptLLM llm = new ScriptLLM();
        llm.eval.add(tool("get_profile", "{}"));
        llm.eval.add(LLMResponse.text("Jordan's profile is ready."));
        assistant(AppFactory.create(repo, llm, Clock.systemUTC()), llm).answer("Show me my profile.");
        String toolResult = llm.captured.get(1).stream().filter(m -> "tool".equals(m.role())).findFirst().orElseThrow().content();
        assertTrue(toolResult.contains("Jordan Lee"));
        assertFalse(toolResult.contains("jordan.lee@example.com"));
        assertFalse(toolResult.contains("416-555-0142"));
        assertFalse(toolResult.contains("\"email\""));
        assertFalse(toolResult.contains("\"phone\""));
        assertEquals("jordan.lee@example.com", repo.load(CandidateProfile.class, "P1").getEmail());
        assertEquals("416-555-0142", repo.load(CandidateProfile.class, "P1").getPhone());
    }

    private static EvalAssistant assistant(CareerAssistantFacade facade, ScriptLLM llm) { return new EvalAssistant(facade, llm); }
    private static LLMResponse tool(String name, String args) { return LLMResponse.tools(List.of(new ToolCall("c" + name, name, args))); }
    private static CareerAssistantFacade tempFacade(ScriptLLM llm) throws Exception { return AppFactory.create(new JsonWorkspaceRepository(Files.createTempDirectory("eval-chat-"), Clock.systemUTC()), llm, Clock.systemUTC()); }
    private static JsonWorkspaceRepository seededRepository() throws Exception {
        var dir = Files.createTempDirectory("eval-chat-seeded-"); EvalSeed.install(dir); return new JsonWorkspaceRepository(dir, Clock.systemUTC());
    }

    private static final class ScriptLLM implements LLMClient {
        final Queue<LLMResponse> eval = new ArrayDeque<>();
        final List<List<Message>> captured = new ArrayList<>();
        LLMResponse agentReply;
        int failAt;
        int calls;
        public String modelName() { return "fake"; }
        public LLMResponse generate(LLMRequest request) {
            calls++;
            if (request.purpose().equals("agent.step")) return agentReply;
            captured.add(List.copyOf(request.messages()));
            if (calls == failAt) throw new LLMException("scripted model failure", false);
            LLMResponse result = eval.poll();
            if (result == null) throw new AssertionError("No scripted response for " + request.purpose());
            return result;
        }
    }
}
