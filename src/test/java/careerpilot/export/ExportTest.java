package careerpilot.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import careerpilot.common.ValidationException;
import careerpilot.domain.JobPosting;
import careerpilot.domain.Resume;
import careerpilot.domain.CoverLetter;
import careerpilot.domain.LetterParagraph;
import careerpilot.domain.Constraints;
import careerpilot.domain.PreparationPlan;
import careerpilot.domain.PreparationTask;
import careerpilot.testsupport.Fixtures;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExportTest {
    @TempDir Path dir;

    private ResolvedSelection selection() {
        JobPosting job = Fixtures.job(null);
        job.assignId("J1");
        Resume r = Fixtures.baseResume().deepCopy();
        r.assignId("R2");
        r.setTitle("Resume for J1");
        return new ResolvedSelection(job, r, null, null);
    }

    @Test
    void sameDirectorStepsProduceDifferentFormats() {
        ApplicationPackageDirector director = new ApplicationPackageDirector();
        ApplicationPackage md = director.construct(new MarkdownPackageBuilder(), selection());
        ApplicationPackage txt = director.construct(new TextPackageBuilder(), selection());
        assertTrue(md.files().containsKey("resume.md"));
        assertTrue(md.files().get("resume.md").startsWith("# Resume for J1"));
        assertTrue(txt.files().containsKey("resume.txt"));
        assertTrue(md.files().get("MANIFEST.txt").contains("Resume:R2"));
        assertEquals(md.sourceRevisions().keySet(), txt.sourceRevisions().keySet());
    }

    @Test
    void writerCreatesTheFolderAndRefusesToOverwrite() throws Exception {
        ApplicationPackage pkg = new ApplicationPackageDirector().construct(new MarkdownPackageBuilder(), selection());
        Path out = new FileExporter().write(pkg, dir.resolve("pkg"));
        assertTrue(Files.exists(out.resolve("resume.md")));
        assertThrows(ValidationException.class, () -> new FileExporter().write(pkg, dir.resolve("pkg")));
        try (var files = Files.list(dir)) {
            assertEquals(1, files.count());
        }
    }

    @Test
    void textBuilderIncludesResumeLetterPlanAndDependencies() {
        JobPosting job = Fixtures.job(null); job.assignId("J1");
        Resume resume = Fixtures.baseResume().deepCopy(); resume.assignId("R2"); resume.setTitle("Resume for J1");
        CoverLetter letter = new CoverLetter("P1", "J1", "professional", java.util.List.of(new LetterParagraph("I built REST APIs.", java.util.List.of())));
        letter.assignId("L1");
        PreparationPlan plan = new PreparationPlan("P1", "J1", new Constraints(120, null, null), "Prepare the application",
                java.util.List.of(new PreparationTask("T1", "Review API", 30, java.util.List.of()), new PreparationTask("T2", "Submit", 15, java.util.List.of("T1"))));
        plan.assignId("PL1");
        ApplicationPackage text = new ApplicationPackageDirector().construct(new TextPackageBuilder(), new ResolvedSelection(job, resume, letter, plan));
        assertTrue(text.files().get("resume.txt").contains("RESUME FOR J1"));
        assertEquals("I built REST APIs.\n", text.files().get("cover-letter.txt"));
        assertTrue(text.files().get("plan.txt").contains("T2. Submit (15 min, after T1)"));
        assertTrue(text.files().get("plan.txt").contains("Total: 45 of 120 minutes"));
        assertTrue(text.files().get("MANIFEST.txt").contains("Nothing in this package was submitted"));
    }

    @Test
    void exporterCleansUpAndReportsWhenDestinationParentIsAFile() throws Exception {
        ApplicationPackage pkg = new ApplicationPackageDirector().construct(new MarkdownPackageBuilder(), selection());
        Path blocker = dir.resolve("not-a-folder");
        Files.writeString(blocker, "file");
        assertThrows(careerpilot.common.CareerPilotException.class,
                () -> new FileExporter().write(pkg, blocker.resolve("package")));
        try (var entries = Files.list(dir)) { assertEquals(1, entries.count()); }
        assertEquals("file", Files.readString(blocker));
    }
}
