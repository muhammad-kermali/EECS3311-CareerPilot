package careerpilot.eval;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.util.Comparator;
import java.util.List;

/** Recreates a clean evaluation workspace from the checked-in, fixed seed records. */
final class EvalSeed {
    private static final List<String> RECORDS = List.of(
            "CandidateProfile/P1.json", "Resume/R1.json", "JobPosting/J1.json");
    private EvalSeed() { }

    static void install(Path workspace) throws IOException {
        Path root = workspace.toAbsolutePath().normalize();
        if (root.getParent() == null) throw new IOException("Refusing to use a filesystem root as the evaluation workspace");
        if (Files.exists(root)) {
            try (var walk = Files.walk(root)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
            }
        }
        for (String record : RECORDS) {
            Path target = root.resolve(record);
            Files.createDirectories(target.getParent());
            try (InputStream in = EvalSeed.class.getResourceAsStream("/eval-seed/" + record)) {
                if (in == null) throw new IOException("Missing packaged evaluation seed: " + record);
                Files.copy(in, target);
            }
        }
    }
}
