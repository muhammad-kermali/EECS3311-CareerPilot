package careerpilot.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import careerpilot.domain.Constraints;
import careerpilot.domain.PreparationPlan;
import careerpilot.domain.PreparationTask;
import careerpilot.domain.ValidationResult;
import careerpilot.testsupport.Fixtures;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanValidatorTest {
    private final PlanValidator validator = new PlanValidator(Fixtures.clock());
    private final Constraints twoHours = new Constraints(120, LocalDate.of(2026, 11, 30), null);

    private static PreparationPlan plan(Constraints c, PreparationTask... tasks) { return new PreparationPlan("P1", "J1", c, "", List.of(tasks)); }

    @Test
    void validPlanWithinTimeIsFeasible() {
        ValidationResult r = validator.validate(plan(twoHours, new PreparationTask("T1", "Tailor resume", 30, List.of()),
                new PreparationTask("T2", "Submit", 15, List.of("T1"))), twoHours);
        assertTrue(r.valid());
        assertTrue(r.feasible());
    }

    @Test
    void cycleIsDetected() {
        ValidationResult r = validator.validate(plan(twoHours, new PreparationTask("T1", "A", 10, List.of("T2")),
                new PreparationTask("T2", "B", 10, List.of("T1"))), twoHours);
        assertFalse(r.valid());
        assertTrue(r.errors().stream().anyMatch(e -> e.contains("circular")));
    }

    @Test
    void unknownDependencyAndDuplicateIdsAreErrors() {
        ValidationResult r = validator.validate(plan(twoHours, new PreparationTask("T1", "A", 10, List.of("T9")),
                new PreparationTask("T1", "B", 10, List.of())), twoHours);
        assertTrue(r.errors().stream().anyMatch(e -> e.contains("unknown task T9")));
        assertTrue(r.errors().stream().anyMatch(e -> e.contains("duplicate task ID T1")));
    }

    @Test
    void wellFormedButTooLongIsValidButNotFeasible() {
        ValidationResult r = validator.validate(plan(twoHours, new PreparationTask("T1", "Big task", 200, List.of())), twoHours);
        assertTrue(r.valid());
        assertFalse(r.feasible());
    }

    @Test
    void pastDeadlineIsNotFeasible() {
        Constraints past = new Constraints(120, LocalDate.of(2026, 10, 1), null);
        assertFalse(validator.validate(plan(past, new PreparationTask("T1", "A", 10, List.of())), past).feasible());
    }

    @Test
    void exactTimeBudgetIsFeasibleAndTodayDeadlineIsAllowed() {
        Constraints exact = new Constraints(120, LocalDate.of(2026, 11, 1), null);
        ValidationResult r = validator.validate(plan(exact, new PreparationTask("T1", "Use every minute", 120, List.of())), exact);
        assertTrue(r.valid());
        assertTrue(r.feasible());
        assertEquals(120, r.totalMinutes());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("90%")));
    }

    @Test
    void yesterdayDeadlineIsRejectedButBoundaryIsWellFormed() {
        Constraints yesterday = new Constraints(120, LocalDate.of(2026, 10, 31), null);
        ValidationResult r = validator.validate(plan(yesterday, new PreparationTask("T1", "A", 1, List.of())), yesterday);
        assertTrue(r.valid());
        assertFalse(r.feasible());
        assertTrue(r.errors().stream().anyMatch(e -> e.contains("already passed")));
    }

    @Test
    void taskMinuteAndDescriptionBoundariesAreChecked() {
        Constraints generous = new Constraints(600, null, null);
        ValidationResult r = validator.validate(plan(generous,
                new PreparationTask("T1", "Minimum", 1, List.of()),
                new PreparationTask("T2", "Long but valid", 481, List.of("T1"))), generous);
        assertTrue(r.valid());
        assertTrue(r.feasible());
        assertTrue(r.warnings().stream().anyMatch(w -> w.contains("longer than 8 hours")));
        ValidationResult invalid = validator.validate(plan(twoHours, new PreparationTask("T1", "", 0, List.of())), twoHours);
        assertFalse(invalid.valid());
    }
}
