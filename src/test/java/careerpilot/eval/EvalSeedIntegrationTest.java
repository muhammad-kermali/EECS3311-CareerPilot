package careerpilot.eval;

import static org.junit.jupiter.api.Assertions.*;

import careerpilot.ai.*;
import careerpilot.app.*;
import careerpilot.domain.*;
import careerpilot.storage.JsonWorkspaceRepository;
import java.nio.file.Files;
import java.time.Clock;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class EvalSeedIntegrationTest {
    @Test void installsReadableProfileResumeAndJobRecords() throws Exception {
        var workspace = Files.createTempDirectory("careerpilot-seed-test-");
        EvalSeed.install(workspace);
        var repository = new JsonWorkspaceRepository(workspace, Clock.systemUTC());
        LLMClient neverCalled = new LLMClient() {
            public String modelName() { return "fake"; }
            public LLMResponse generate(LLMRequest request) { fail("GET_PROFILE and GET_JOB must not call the model"); return null; }
        };
        CareerAssistantFacade facade = AppFactory.create(repository, neverCalled, Clock.systemUTC());

        CandidateProfile profile = facade.execute(FeatureRequest.of(Operation.GET_PROFILE).with("profileId", "P1")).payload(CandidateProfile.class);
        JobPosting job = facade.execute(FeatureRequest.of(Operation.GET_JOB).with("jobId", "J1")).payload(JobPosting.class);
        assertEquals("Jordan Lee", profile.getFullName());
        assertEquals("R1", profile.getBaseResumeId());
        assertEquals(LocalDate.of(2027, 1, 31), job.getDeadline());
        assertTrue(job.getRequirements().stream().allMatch(r -> job.getSourceText().contains(r.getSourceSpan())));
        assertTrue(profile.resolveEvidence("experience:E1:bullet:0").orElseThrow().contains("Java Spring Boot REST API"));
        assertEquals("2025-05", profile.getExperience().get(0).getStart());
        assertEquals("2022-09", profile.getEducation().get(0).getStart());
        Resume resume = repository.load(Resume.class, "R1");
        assertTrue(resume.render().contains("May 2025 - Aug 2025"));
    }
}
