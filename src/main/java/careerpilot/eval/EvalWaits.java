package careerpilot.eval;

/** Per-call wait accounting used only for concise eval diagnostics. */
final class EvalWaits {
    private static final ThreadLocal<Long> WAITED = ThreadLocal.withInitial(() -> 0L);
    private EvalWaits() { }
    static void add(long millis) { if (millis > 0) WAITED.set(WAITED.get() + millis); }
    static long take() { long value = WAITED.get(); WAITED.remove(); return value; }
}
