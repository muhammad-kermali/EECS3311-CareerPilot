package careerpilot.agent.tools;

import static org.junit.jupiter.api.Assertions.*;

import careerpilot.agent.RunContext;
import careerpilot.agent.ToolRegistry;
import careerpilot.agent.ToolResult;
import careerpilot.ai.StructuredOutput;
import careerpilot.domain.Constraints;
import careerpilot.service.AnalysisService;
import careerpilot.service.DocumentService;
import careerpilot.service.EvidenceValidator;
import careerpilot.service.PlanValidator;
import careerpilot.storage.JsonWorkspaceRepository;
import careerpilot.testsupport.Fixtures;
import careerpilot.testsupport.MockLLMClient;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AgentToolsTest {
    @TempDir Path dir;
    private JsonWorkspaceRepository repo;
    private MockLLMClient llm;
    private RunContext context;
    private ToolRegistry registry;

    @BeforeEach void setUp() {
        repo = new JsonWorkspaceRepository(dir, Fixtures.clock());
        Fixtures.seed(repo);
        llm = new MockLLMClient();
        context = new RunContext("P1", "J1", new Constraints(120, LocalDate.of(2027, 1, 31), null));
        StructuredOutput ai = new StructuredOutput(llm);
        EvidenceValidator evidence = new EvidenceValidator();
        AnalysisService analysis = new AnalysisService(repo, ai, evidence);
        DocumentService documents = new DocumentService(repo, ai, evidence, analysis);
        registry = new ToolRegistry()
                .register(new GetProfileTool(repo)).register(new GetJobTool(repo))
                .register(new AnalyzeFitTool(analysis, repo)).register(new InspectDocumentsTool(documents))
                .register(new DraftApplicationTool(documents)).register(new ValidatePlanTool(new PlanValidator(Fixtures.clock())));
    }

    private ToolResult call(String name, String args) { return registry.executeTool(name, args, "c1", context); }
    private ToolResult call(String name, String args, RunContext scope) { return registry.executeTool(name, args, "c1", scope); }

    @Test void getProfileAndJobReturnScopedRecordsAndRejectMissingUnknownOrOutOfScopeIds() {
        ToolResult p = call("get_profile", "{\"profileId\":\"P1\"}");
        assertTrue(p.success()); assertTrue(p.toJson().contains("\"profileId\":\"P1\""));
        assertTrue(call("get_job", "{\"jobId\":\"J1\"}").success());
        assertTrue(call("get_profile", "{}").rejected());
        assertFalse(call("get_job", "{\"jobId\":\"J404\"}").success());
        assertTrue(call("get_job", "{\"jobId\":12}").rejected());
        assertTrue(call("get_profile", "{\"profileId\":\"P2\"}").error().contains("outside this run's scope"));
        assertTrue(call("get_job", "{\"jobId\":\"J2\"}").error().contains("outside this run's scope"));
        assertFalse(call("get_profile", "{\"profileId\":\"P404\"}", new RunContext("P404", "J1", context.constraints())).success());
        assertFalse(call("get_job", "{\"jobId\":\"J404\"}", new RunContext("P1", "J404", context.constraints())).success());
    }

    @Test void analyzeFitReturnsReportAndHandlesRefreshUnknownAndInvalidJson() {
        llm.thenText("{\"summary\":\"Java supported\",\"matches\":["
                + "{\"requirementId\":\"REQ1\",\"level\":\"SUPPORTED\",\"explanation\":\"\",\"evidence\":[{\"path\":\"experience:E1:bullet:0\",\"quote\":\"Java Spring Boot REST API\"}]},"
                + "{\"requirementId\":\"REQ2\",\"level\":\"SUPPORTED\",\"explanation\":\"\",\"evidence\":[{\"path\":\"experience:E1:bullet:1\",\"quote\":\"SQL\"}]}]}");
        ToolResult result = call("analyze_fit", "{\"profileId\":\"P1\",\"jobId\":\"J1\"}");
        assertTrue(result.success(), result::error);
        assertTrue(call("analyze_fit", "{\"profileId\":\"P1\",\"jobId\":\"J1\"}").toJson().contains("reusedExisting"));
        assertTrue(call("analyze_fit", "{\"profileId\":\"P1\"}").rejected());
        assertFalse(call("analyze_fit", "{\"profileId\":\"P1\",\"jobId\":\"J404\"}").success());
        assertFalse(call("analyze_fit", "{\"profileId\":\"P1\",\"jobId\":\"J404\"}", new RunContext("P1", "J404", context.constraints())).success());
        assertTrue(call("analyze_fit", "not-json").rejected());
    }

    @Test void inspectDocumentsReportsMissingAndInvalidOrUnknownRecords() {
        ToolResult result = call("inspect_documents", "{\"profileId\":\"P1\",\"jobId\":\"J1\"}");
        assertTrue(result.success()); assertTrue(result.toJson().contains("missing"));
        assertTrue(call("inspect_documents", "{\"profileId\":\"P1\"}").rejected());
        assertFalse(call("inspect_documents", "{\"profileId\":\"P1\",\"jobId\":\"J404\"}").success());
        assertFalse(call("inspect_documents", "{\"profileId\":\"P1\",\"jobId\":\"J404\"}", new RunContext("P1", "J404", context.constraints())).success());
        assertTrue(call("inspect_documents", "{\"profileId\":\"P2\",\"jobId\":\"J1\"}").error().contains("outside this run's scope"));
    }

    @Test void draftApplicationCreatesPreviewAndRejectsInvalidTypeDuplicateAndUnknownJob() {
        llm.thenText("{\"changes\":[]}");
        ToolResult resume = call("draft_application", "{\"profileId\":\"P1\",\"jobId\":\"J1\",\"documentType\":\"resume\"}");
        assertTrue(resume.success(), resume::error); assertTrue(resume.toJson().contains("\"saved\":false"));
        llm.thenText("{\"paragraphs\":[{\"text\":\"Dear Hiring Manager,\",\"evidence\":[]},"
                + "{\"text\":\"I am interested in this role.\",\"evidence\":[]},"
                + "{\"text\":\"Sincerely, Jordan Lee\",\"evidence\":[]}]}");
        ToolResult letter = call("draft_application", "{\"profileId\":\"P1\",\"jobId\":\"J1\",\"documentType\":\"letter\"}");
        assertTrue(letter.success(), letter::error); assertTrue(letter.toJson().contains("\"saved\":false"));
        assertTrue(call("draft_application", "{\"profileId\":\"P1\",\"jobId\":\"J1\"}").rejected());
        assertTrue(call("draft_application", "{\"profileId\":\"P1\",\"jobId\":\"J1\",\"documentType\":\"pdf\"}").rejected());
        assertFalse(call("draft_application", "{\"profileId\":\"P1\",\"jobId\":\"J404\",\"documentType\":\"resume\"}").success());
        assertFalse(call("draft_application", "{\"profileId\":\"P1\",\"jobId\":\"J404\",\"documentType\":\"resume\"}", new RunContext("P1", "J404", context.constraints())).success());
        assertTrue(call("draft_application", "{\"profileId\":\"P2\",\"jobId\":\"J1\",\"documentType\":\"letter\"}").error().contains("outside this run's scope"));
    }

    @Test void validatePlanReturnsValidationAndHandlesBadTasksAndMissingArguments() {
        ToolResult valid = call("validate_plan", "{\"tasks\":[{\"id\":\"T1\",\"description\":\"Review requirements\",\"minutes\":60}]}");
        assertTrue(valid.success()); assertTrue(valid.toJson().contains("\"valid\":true"));
        ToolResult invalid = call("validate_plan", "{\"tasks\":[{\"id\":\"T1\",\"description\":\"\",\"minutes\":0}]}");
        assertTrue(invalid.success()); assertTrue(invalid.toJson().contains("\"valid\":false"));
        assertTrue(call("validate_plan", "{}").rejected());
        assertTrue(call("validate_plan", "{\"tasks\":[\"bad\"]}").error().contains("each task must be an object"));
        assertTrue(call("validate_plan", "{\"tasks\":[{\"id\":\"T1\",\"description\":\"x\",\"minutes\":\"bad\"}]}").error().contains("whole number"));
    }

    @Test void unknownToolAndMalformedArgumentsAreRejected() {
        assertTrue(call("no_such_tool", "{}").rejected());
        assertTrue(call("get_job", "[]").rejected());
    }
}
