package careerpilot.eval;

import static org.junit.jupiter.api.Assertions.*;

import careerpilot.ai.*;
import careerpilot.app.*;
import careerpilot.domain.*;
import careerpilot.storage.JsonWorkspaceRepository;
import java.nio.file.Files;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;

class EvalAssistantTest {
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

    @Test void saveRequestsForResumeOrLetterAreAnsweredAsPreviewOnly() throws Exception {
        ScriptLLM llm = new ScriptLLM();
        EvalAssistant assistant = assistant(tempFacade(llm), llm);
        String answer = assistant.answer("Please save the tailored resume.");
        assertTrue(answer.contains("preview-only"));
        assertEquals(0, llm.calls);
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
