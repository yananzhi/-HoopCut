package app.hoopcut.local;

/** A candidate basketball hit shown in the review list (detected or manually marked). */
final class Hit {
    double time;
    boolean keep;
    boolean manual;
    String source; // "refined" | "coarse" (需核对) | "manual"

    Hit(double time, boolean keep, boolean manual) {
        this(time, keep, manual, manual ? "manual" : "refined");
    }

    Hit(double time, boolean keep, boolean manual, String source) {
        this.time = time;
        this.keep = keep;
        this.manual = manual;
        this.source = source == null ? (manual ? "manual" : "refined") : source;
    }

    boolean pending() {
        return !manual && "coarse".equals(source);
    }
}
