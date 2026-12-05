package careerpilot.parsing;

import static org.junit.jupiter.api.Assertions.*;

import careerpilot.app.AppFactory;
import careerpilot.app.FeatureRequest;
import careerpilot.app.Operation;
import careerpilot.common.ValidationException;
import careerpilot.storage.JsonWorkspaceRepository;
import careerpilot.testsupport.Fixtures;
import careerpilot.testsupport.MockLLMClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ResumeImporterTest {
    @TempDir Path dir;

    @Test void parsesTextBasedPdfTxtAndMarkdownFiles() throws Exception {
        Path pdf = dir.resolve("resume.pdf");
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage());
            try (PDPageContentStream stream = new PDPageContentStream(doc, doc.getPage(0))) {
                stream.beginText(); stream.setFont(PDType1Font.HELVETICA, 12); stream.newLineAtOffset(50, 700);
                stream.showText("Jordan Lee Software Developer Java REST API and SQL experience"); stream.endText();
            }
            doc.save(pdf.toFile());
        }
        SourceText pdfText = new PdfResumeImporter().importText(pdf);
        assertTrue(pdfText.text().contains("Software Developer")); assertEquals(1, pdfText.pageCount());

        Path txt = dir.resolve("resume.txt");
        Files.writeString(txt, "Jordan Lee\r\nSoftware Developer with Java REST API and SQL experience.");
        assertTrue(new TxtResumeImporter().importText(txt).text().contains("\n"));
        Path md = dir.resolve("resume.md");
        Files.writeString(md, "# Jordan Lee\nSoftware Developer with Java REST API and SQL experience.");
        assertTrue(new TxtResumeImporter().importText(md).text().contains("# Jordan Lee"));
    }

    @Test void rejectsEmptyAndMissingFiles() throws Exception {
        Path empty = dir.resolve("empty.txt"); Files.createFile(empty);
        ValidationException e = assertThrows(ValidationException.class, () -> new TxtResumeImporter().importText(empty));
        assertTrue(e.getMessage().contains("empty"));
        assertTrue(assertThrows(ValidationException.class,
                () -> new TxtResumeImporter().importText(dir.resolve("missing.txt"))).getMessage().contains("File not found"));
    }

    @Test void rejectsFilesOverFiveMegabytes() throws Exception {
        Path large = dir.resolve("large.txt");
        try (var out = Files.newOutputStream(large)) {
            byte[] chunk = new byte[64 * 1024];
            long remaining = ResumeImporter.MAX_BYTES + 1;
            while (remaining > 0) { int n = (int) Math.min(chunk.length, remaining); out.write(chunk, 0, n); remaining -= n; }
        }
        assertTrue(assertThrows(ValidationException.class, () -> new TxtResumeImporter().importText(large))
                .getMessage().contains("5 MB"));
    }

    @Test void rejectsUnsupportedFileTypeBeforeAnyModelCall() throws Exception {
        Path file = dir.resolve("resume.docx"); Files.writeString(file, "not a supported resume format");
        var facade = AppFactory.create(new JsonWorkspaceRepository(dir.resolve("workspace"), Fixtures.clock()), new MockLLMClient(), Fixtures.clock());
        var result = facade.execute(FeatureRequest.of(Operation.IMPORT_RESUME).with("path", file.toString()));
        assertFalse(result.isOk()); assertTrue(result.error().contains("Unsupported file type"));
    }

    @Test void rejectsPdfThatIsNotReadablePdf() throws Exception {
        Path invalid = dir.resolve("broken.pdf"); Files.writeString(invalid, "not really a PDF and under thirty characters");
        assertTrue(assertThrows(ValidationException.class, () -> new PdfResumeImporter().importText(invalid))
                .getMessage().contains("Could not read PDF"));
    }
}
