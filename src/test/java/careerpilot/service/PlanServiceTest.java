package careerpilot.service;

import static org.junit.jupiter.api.Assertions.*;

import careerpilot.agent.AgentResult;
import careerpilot.agent.AgentStatus;
import careerpilot.agent.CareerAgent;
import careerpilot.agent.ToolRegistry;
import careerpilot.ai.LLMClient;
import careerpilot.ai.LLMResponse;
import careerpilot.ai.LLMRequest;
import careerpilot.common.ValidationException;
import careerpilot.domain.Constraints;
import careerpilot.domain.PreparationPlan;
import careerpilot.domain.PreparationTask;
import careerpilot.storage.JsonWorkspaceRepository;
import careerpilot.testsupport.Fixtures;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlanServiceTest {
    @TempDir Path dir;
    private PlanService service;
    private AtomicInteger calls;
    private String[] ids;

    @BeforeEach void setUp() {
        JsonWorkspaceRepository repo = new JsonWorkspaceRepository(dir, Fixtures.clock());
        ids = Fixtures.seed(repo);
        calls = new AtomicInteger();
        LLMClient unused = new LLMClient() {
            public String modelName() { return "fake"; }
            public LLMResponse generate(LLMRequest request) { throw new AssertionError("fake agent override should avoid model access"); }
        };
        CareerAgent fakeAgent = new CareerAgent(unused, new ToolRegistry(), 1, java.time.Duration.ofSeconds(1), Fixtures.clock()) {
            @Override public AgentResult run(String goal, careerpilot.agent.RunContext ctx) {
                calls.incrementAndGet();
                int minutes = ctx.constraints().availableMinutes();
                PreparationPlan plan = new PreparationPlan(ctx.profileId(), ctx.jobId(), ctx.constraints(), "exact budget",
                        List.of(new PreparationTask("T1", "Prepare", minutes, List.of())));
                return new AgentResult(AgentStatus.PLAN_PROPOSED, plan, "ok", null, List.of(), List.of(), 0);
            }
        };
        service = new PlanService(repo, fakeAgent, new PlanValidator(Fixtures.clock()));
    }

    @Test void availableTimeMinimumAndMaximumAreAccepted() {
        for (int minutes : List.of(15, 2400)) {
            PreparationPreview preview = service.prepareApplication(ids[0], ids[1], new Constraints(minutes, null, null));
            assertTrue(preview.validation().feasible());
            assertEquals(minutes, preview.plan().totalMinutes());
            assertEquals(minutes, preview.constraints().availableMinutes());
        }
        assertEquals(2, calls.get());
    }

    @Test void availableTimeOutsideMinimumAndMaximumIsRejectedBeforeAgent() {
        assertThrows(ValidationException.class, () -> service.prepareApplication(ids[0], ids[1], new Constraints(14, null, null)));
        assertThrows(ValidationException.class, () -> service.prepareApplication(ids[0], ids[1], new Constraints(2401, null, null)));
        assertEquals(0, calls.get());
    }
}
