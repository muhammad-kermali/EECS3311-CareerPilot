package careerpilot.service;

import static org.junit.jupiter.api.Assertions.*;

import careerpilot.ai.StructuredOutput;
import careerpilot.common.ValidationException;
import careerpilot.domain.QuestionSet;
import careerpilot.storage.JsonWorkspaceRepository;
import careerpilot.testsupport.Fixtures;
import careerpilot.testsupport.MockLLMClient;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InterviewServiceTest {
    @TempDir Path dir;
    private JsonWorkspaceRepository repo;
    private MockLLMClient fake;
    private InterviewService service;
    private String[] ids;

    @BeforeEach void setUp() {
        repo = new JsonWorkspaceRepository(dir, Fixtures.clock());
        ids = Fixtures.seed(repo);
        fake = new MockLLMClient();
        service = new InterviewService(repo, new StructuredOutput(fake), Fixtures.clock());
    }

    @Test void questionCountAcceptsOneAndTwentyAndNormalizesFocus() {
        fake.thenText(questions(1)).thenText(questions(20));
        QuestionSet one = service.previewQuestions(ids[0], ids[1], 1, "Behavioral");
        QuestionSet twenty = service.previewQuestions(ids[0], ids[1], 20, "mixed");
        assertEquals(1, one.getQuestions().size());
        assertEquals("behavioural", one.getFocus());
        assertEquals(20, twenty.getQuestions().size());
        assertEquals(0, repo.list(QuestionSet.class, null).size(), "preview should not save");
    }

    @Test void questionCountZeroAndTwentyOneAndUnknownFocusAreRejectedBeforeAi() {
        assertThrows(ValidationException.class, () -> service.previewQuestions(ids[0], ids[1], 0, "mixed"));
        assertThrows(ValidationException.class, () -> service.previewQuestions(ids[0], ids[1], 21, "mixed"));
        assertThrows(ValidationException.class, () -> service.previewQuestions(ids[0], ids[1], 1, "unfamiliar"));
        assertTrue(fake.requests.isEmpty());
    }

    @Test void wrongRequirementIdTriggersOneRepairThenReportsInvalidOutput() {
        fake.thenText("{\"questions\":[{\"prompt\":\"Question\",\"requirementIds\":[\"REQ99\"]}]}")
                .thenText("{\"questions\":[{\"prompt\":\"Question\",\"requirementIds\":[\"REQ99\"]}]}");
        assertThrows(careerpilot.common.AiOutputException.class, () -> service.previewQuestions(ids[0], ids[1], 1, "technical"));
        assertEquals(2, fake.requests.size());
    }

    private static String questions(int count) {
        StringBuilder json = new StringBuilder("{\"questions\":[");
        for (int i = 1; i <= count; i++) {
            if (i > 1) json.append(',');
            json.append("{\"prompt\":\"Question ").append(i).append("?\",\"requirementIds\":[\"REQ1\"],\"criteria\":[\"Explain approach\"]}");
        }
        return json.append("]}").toString();
    }
}
