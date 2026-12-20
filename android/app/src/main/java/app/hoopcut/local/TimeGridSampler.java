package app.hoopcut.local;

/**
 * Fixed absolute time grid: targets are start + k * step (seconds), independent of frame rate.
 * Frames are accepted when they are the closest video frame to the next target (within half a
 * frame interval). Mirrors vision.py TimeGridSampler.
 */
final class TimeGridSampler {
    private final double end;
    private final double step;
    private final double halfFrame;
    private double nextTarget;

    TimeGridSampler(double start, double end, double step, double halfFrame) {
        this.end = end;
        this.step = step;
        this.halfFrame = halfFrame;
        this.nextTarget = start;
    }

    boolean active() {
        return nextTarget <= end + 1e-9;
    }

    double nextTarget() {
        return nextTarget;
    }

    boolean accept(double timeSeconds) {
        if (!active() || timeSeconds + halfFrame < nextTarget) return false;
        nextTarget += step;
        while (nextTarget <= end + 1e-9 && nextTarget + halfFrame <= timeSeconds) {
            nextTarget += step;
        }
        return true;
    }
}
