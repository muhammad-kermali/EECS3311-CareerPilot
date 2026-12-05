package careerpilot.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.nio.file.Path;
import careerpilot.ai.StructuredOutput;
import careerpilot.domain.JobPreview;
import careerpilot.storage.JsonWorkspaceRepository;
import careerpilot.testsupport.Fixtures;
import careerpilot.testsupport.MockLLMClient;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

class JobServiceDeadlineTest {
    @TempDir Path dir;
    @Test
    void detectsCommonDeadlinePhrases() {
        assertEquals(LocalDate.of(2027, 1, 31), JobService.detectDeadline("Apply by January 31, 2027."));
        assertEquals(LocalDate.of(2026, 12, 5), JobService.detectDeadline("Closing date: 2026-12-05"));
        assertEquals(LocalDate.of(2026, 12, 1), JobService.detectDeadline("Applications close Dec. 1, 2026"));
    }

    @Test
    void unknownDeadlineStaysBlank() {
        assertNull(JobService.detectDeadline("We review applications on a rolling basis."));
    }

    @Test
    void invalidDateIsIgnoredAndUnquotedRequirementsSurviveRepair() throws Exception {
        assertNull(JobService.detectDeadline("Deadline: 2026-99-99"));
        JsonWorkspaceRepository repo = new JsonWorkspaceRepository(dir, Fixtures.clock());
        MockLLMClient fake = new MockLLMClient()
                .thenText("{\"title\":\"Junior Developer\",\"requirements\":["
                        + "{\"text\":\"Java APIs\",\"sourceSpan\":\"REST APIs in Java\",\"category\":\"technical\"},"
                        + "{\"text\":\"Cloud\",\"sourceSpan\":\"Excellent cloud experience\",\"category\":\"technical\"}]}")
                .thenText("{\"title\":\"Junior Developer\",\"requirements\":["
                        + "{\"text\":\"Java APIs\",\"sourceSpan\":\"REST APIs in Java\",\"category\":\"technical\"},"
                        + "{\"text\":\"Cloud\",\"sourceSpan\":\"Excellent cloud experience\",\"category\":\"technical\"}]}");
        JobService service = new JobService(repo, new StructuredOutput(fake));
        JobPreview preview = service.analyzeJob("We need REST APIs in Java and SQL skills. Apply by January 31, 2027.", "Northwind", null, null);
        assertEquals(LocalDate.of(2027, 1, 31), preview.job().getDeadline());
        assertEquals(1, preview.job().getRequirements().size());
        assertEquals("REST APIs in Java", preview.job().getRequirements().get(0).getSourceSpan());
        assertTrue(preview.warnings().stream().anyMatch(w -> w.contains("dropped")));
        assertEquals(2, fake.requests.size());
    }
}
