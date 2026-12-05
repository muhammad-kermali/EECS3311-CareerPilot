package careerpilot.eval;

import static org.junit.jupiter.api.Assertions.*;

import careerpilot.domain.ApplicationStatus;
import careerpilot.service.ApplicationChanges;
import careerpilot.service.ApplicationService;
import careerpilot.storage.JsonWorkspaceRepository;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Seed, update through the real application service, reopen JSON state, and verify overdue calculation. */
class EvalWorkspaceApplicationIntegrationTest {
    @TempDir Path workspace;

    @Test void seededJobUpdatePersistsAndReloadsAsOverdueWithoutAi() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-05T12:00:00Z"), ZoneOffset.UTC);
        EvalSeed.install(workspace);
        JsonWorkspaceRepository firstRepo = new JsonWorkspaceRepository(workspace, clock);
        ApplicationService first = new ApplicationService(firstRepo, clock);
        var updated = first.updateApplication("J1", new ApplicationChanges(null, "awaiting review", "2026-12-04", null), null);
        assertEquals(ApplicationStatus.SAVED, updated.getStatus());

        JsonWorkspaceRepository reloadedRepo = new JsonWorkspaceRepository(workspace, clock);
        ApplicationService reloaded = new ApplicationService(reloadedRepo, clock);
        var overdue = reloaded.listApplications(null, true);
        assertEquals(1, overdue.size());
        assertEquals("J1", overdue.get(0).record().getJobId());
        assertEquals("awaiting review", overdue.get(0).record().getNotes());
        assertTrue(overdue.get(0).overdue());
    }
}
