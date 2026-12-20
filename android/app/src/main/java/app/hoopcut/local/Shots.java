package app.hoopcut.local;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * YOLOv8n two-stage tracking rules and candidate-window helpers, ported from vision.py
 * (YOLOv8n profile: no net detections, fixed-time sampling, relaxed long-pair guards).
 */
final class Shots {
    enum Mode {
        AUTO(0.55), FIXED(2.5), MOVING(0.26);
        final double retention;
        Mode(double retention) { this.retention = retention; }
    }

    static final double COARSE_STEP_FIXED = 0.2;
    static final double COARSE_STEP_MOVING = 1.0 / 6.0;
    static final double REFINE_STEP = 0.08;
    static final double PATH_RETAIN = 0.9;
    static final double PAIR_WINDOW = 0.8;
    static final double CROSSING_LIMIT = 0.38;
    static final double LONG_PAIR_SEC = 0.43;
    static final double LONG_PAIR_BX = 0.35;
    static final double LONG_PAIR_PX = 1.0;
    static final double LONG_PAIR_BY = 0.45;
    static final double NET_GUARD_BX = 0.38;
    static final double NET_GUARD_BY = 0.55;
    static final double NO_NET_GUARD_CROSSING = 0.30;
    static final double WINDOW_RADIUS = 2.5;

    record Detection(double x, double y, double width, double score) {}
    record Event(double seconds, double score, String source) {
        Event(double seconds, double score) { this(seconds, score, "refined"); }
        boolean pending() { return "coarse".equals(source); }
    }
    record Hint(double x, double y, double width, double time) {}
    record Seed(double time, Detection rim) {}
    record Crop(int left, int top, int size) {}
    private record Position(double time, double x, double y, double score) {}
    private record RimObservation(double time, double x, double y, double width) {}
    private record Entry(double start, double end, Hint hint) {}

    static final class Window {
        double start;
        double end;
        Hint hint;
        final List<Hint> hints;

        Window(double start, double end, Hint hint, List<Hint> hints) {
            this.start = start;
            this.end = end;
            this.hint = hint;
            this.hints = hints;
        }
    }

    private static final class Rim {
        double x, y, width, seen = Double.NEGATIVE_INFINITY, score;
        int count;
        final ArrayDeque<Position> path = new ArrayDeque<>();

        void update(Detection d, double time) {
            x = d.x;
            y = d.y;
            width = d.width;
            seen = time;
            count++;
            score = Math.max(score, d.score);
        }
    }

    private final Mode mode;
    private final double ttl;
    private final boolean collectSeeds;
    private final List<Rim> rims = new ArrayList<>();
    private final List<Event> hits = new ArrayList<>();
    private final List<Hint> hitRims = new ArrayList<>();
    private final List<Seed> seeds = new ArrayList<>();
    private final List<RimObservation> observations = new ArrayList<>();

    Shots(Mode mode) {
        this(mode, REFINE_STEP, false);
    }

    Shots(Mode mode, double samplePeriod, boolean collectSeeds) {
        this.mode = mode;
        this.ttl = Math.max(mode.retention, samplePeriod * 1.7);
        this.collectSeeds = collectSeeds;
    }

    List<Event> events() { return List.copyOf(hits); }
    int count() { return hits.size(); }
    int seedCount() { return seeds.size(); }
    List<Seed> seeds() { return List.copyOf(seeds); }

    void step(double time, List<Detection> hoops, List<Detection> balls) {
        rims.removeIf(rim -> time - rim.seen > ttl);
        List<Detection> orderedHoops = new ArrayList<>(hoops);
        orderedHoops.sort(Comparator.comparingDouble(Detection::score).reversed());
        for (Detection hoop : orderedHoops) {
            if (!(hoop.width > 0)) continue;
            Rim best = null;
            double nearest = Double.POSITIVE_INFINITY;
            for (Rim rim : rims) {
                double ratio = hoop.width / rim.width;
                if (!(ratio > 0.5 && ratio < 2)) continue;
                double distance = Math.hypot(hoop.x - rim.x, hoop.y - rim.y);
                if (distance < 1.6 * hoop.width && distance < nearest) {
                    best = rim;
                    nearest = distance;
                }
            }
            if (best == null) {
                best = new Rim();
                rims.add(best);
            } else if (best.seen == time) {
                // Second box on the same hoop in the same frame.
                continue;
            }
            best.update(hoop, time);
            observations.add(new RimObservation(time, hoop.x, hoop.y, hoop.width));
        }
        if (rims.size() > 1) {
            List<Rim> sorted = new ArrayList<>(rims);
            sorted.sort((a, b) -> {
                int bySeen = Double.compare(b.seen, a.seen);
                return bySeen != 0 ? bySeen : Integer.compare(b.count, a.count);
            });
            List<Rim> kept = new ArrayList<>();
            for (Rim rim : sorted) {
                boolean duplicate = false;
                for (Rim other : kept) {
                    if (rim.width / other.width > 0.5 && rim.width / other.width < 2
                            && Math.hypot(rim.x - other.x, rim.y - other.y) < 1.2 * Math.max(rim.width, other.width)) {
                        duplicate = true;
                        break;
                    }
                }
                if (!duplicate) kept.add(rim);
            }
            rims.clear();
            rims.addAll(kept);
        }

        for (Rim rim : rims) {
            while (!rim.path.isEmpty() && time - rim.path.peekFirst().time > PATH_RETAIN) {
                rim.path.removeFirst();
            }
            List<Position> close = new ArrayList<>();
            for (Detection ball : balls) {
                double ratio = ball.width / rim.width;
                if (!(ratio > 0.12 && ratio < 1.25)) continue;
                if (!(Math.abs(ball.x - rim.x) < 2.8 * rim.width)) continue;
                double dy = ball.y - rim.y;
                if (!(dy > -3.5 * rim.width && dy < 2.2 * rim.width)) continue;
                close.add(new Position(time, (ball.x - rim.x) / rim.width, dy / rim.width, ball.score));
            }

            if (collectSeeds && rim.count >= 2 && rim.score >= 0.15) {
                for (Detection ball : balls) {
                    double ratio = ball.width / rim.width;
                    double dx = ball.x - rim.x, dy = ball.y - rim.y;
                    if (!(ratio > 0.12 && ratio < 1.25 && Math.abs(dx) < 2.8 * rim.width
                            && dy > -4.8 * rim.width && dy < 2.2 * rim.width)) continue;
                    double bx = dx / rim.width, by = dy / rim.width;
                    if (!(Math.abs(bx) < 2.8 && by > -4.5 && by < 1.8 && ball.score >= 0.08)) continue;
                    if (!seeds.isEmpty()) {
                        Seed last = seeds.get(seeds.size() - 1);
                        if (last.time == time
                                && Math.hypot(last.rim.x - rim.x, last.rim.y - rim.y) <= rim.width) continue;
                    }
                    seeds.add(new Seed(time, new Detection(rim.x, rim.y, rim.width, rim.score)));
                }
            }

            if (rim.count >= 2) {
                for (Position current : close) checkCrossing(rim, current);
            }
            rim.path.addAll(close);
        }
    }

    private void checkCrossing(Rim rim, Position current) {
        if (!(current.y > 0.13 && current.y < 1.65 && Math.abs(current.x) < 0.53 && current.score >= 0.13)) {
            return;
        }
        var previous = rim.path.descendingIterator();
        while (previous.hasNext()) {
            Position p = previous.next();
            double dt = current.time - p.time;
            if (p.y > -0.07 || current.y - p.y < 0.38 || p.score < 0.14 || dt < 0 || dt > PAIR_WINDOW) continue;
            if (dt > LONG_PAIR_SEC && (Math.abs(current.x) > LONG_PAIR_BX || Math.abs(p.x) > LONG_PAIR_PX
                    || current.y < LONG_PAIR_BY)) continue;
            double fraction = -p.y / (current.y - p.y);
            double crossing = p.x + (current.x - p.x) * fraction;
            if (Math.abs(crossing) > CROSSING_LIMIT || Math.abs(p.x - current.x) > 2.3) continue;
            if (Math.abs(current.x) > NET_GUARD_BX && current.y < NET_GUARD_BY
                    && Math.abs(crossing) > NO_NET_GUARD_CROSSING) continue;
            double score = 0.54 + 0.18 * current.score + 0.10 * p.score
                    + 0.08 * (1 - 2 * Math.abs(crossing));
            add(p.time + fraction * dt, score, rim);
            break;
        }
    }

    private void add(double time, double score, Rim rim) {
        if (!hits.isEmpty()) {
            Event last = hits.get(hits.size() - 1);
            if (time - last.seconds < 1.38) {
                if (score <= last.score) return;
                hits.remove(hits.size() - 1);
                hitRims.remove(hitRims.size() - 1);
            }
        }
        double roundedTime = round(time);
        hits.add(new Event(roundedTime, round(Math.min(0.98, score))));
        hitRims.add(rim == null ? null : new Hint(rim.x, rim.y, rim.width, roundedTime));
    }

    /** Build merged coarse candidate windows (vision.py _merge_candidate_windows). */
    List<Window> windows(double durationSeconds) {
        List<Entry> entries = new ArrayList<>();
        for (Seed seed : seeds) {
            Hint hint = new Hint(seed.rim.x, seed.rim.y, seed.rim.width, seed.time);
            entries.add(new Entry(Math.max(0, seed.time - WINDOW_RADIUS),
                    Math.min(durationSeconds, seed.time + WINDOW_RADIUS), hint));
        }
        for (int i = 0; i < hits.size(); i++) {
            Event event = hits.get(i);
            boolean nearSeed = false;
            for (Seed seed : seeds) {
                if (Math.abs(seed.time - event.seconds) < 1.2) { nearSeed = true; break; }
            }
            if (nearSeed) continue;
            Hint hint = i < hitRims.size() ? hitRims.get(i) : null;
            if (hint == null && !observations.isEmpty()) {
                RimObservation nearest = observations.get(0);
                double best = Math.abs(nearest.time - event.seconds);
                for (RimObservation obs : observations) {
                    double d = Math.abs(obs.time - event.seconds);
                    if (d < best) { best = d; nearest = obs; }
                }
                hint = new Hint(nearest.x, nearest.y, nearest.width, event.seconds);
            }
            entries.add(new Entry(Math.max(0, event.seconds - WINDOW_RADIUS),
                    Math.min(durationSeconds, event.seconds + WINDOW_RADIUS), hint));
        }
        entries.sort(Comparator.comparingDouble((Entry e) -> e.start).thenComparingDouble(e -> e.end));

        List<Window> windows = new ArrayList<>();
        for (Entry entry : entries) {
            List<Integer> matching = new ArrayList<>();
            for (int i = 0; i < windows.size(); i++) {
                Window window = windows.get(i);
                if (window.end < entry.start) continue;
                if (mode == Mode.MOVING || compatible(window.hint, entry.hint)) matching.add(i);
            }
            if (matching.isEmpty()) {
                List<Hint> hints = new ArrayList<>();
                if (entry.hint != null) hints.add(entry.hint);
                windows.add(new Window(entry.start, entry.end, entry.hint, hints));
                continue;
            }
            Window base = windows.get(matching.get(0));
            base.start = Math.min(base.start, entry.start);
            base.end = Math.max(base.end, entry.end);
            if (base.hint == null) base.hint = entry.hint;
            if (entry.hint != null) base.hints.add(entry.hint);
            for (int j = matching.size() - 1; j >= 1; j--) {
                Window other = windows.remove((int) matching.get(j));
                base.start = Math.min(base.start, other.start);
                base.end = Math.max(base.end, other.end);
                if (base.hint == null) base.hint = other.hint;
                base.hints.addAll(other.hints);
            }
        }
        windows.sort(Comparator.comparingDouble(w -> w.start));
        return windows;
    }

    private static boolean compatible(Hint left, Hint right) {
        if (left == null || right == null) return true;
        double lw = Math.max(1, left.width), rw = Math.max(1, right.width);
        double ratio = lw / rw;
        if (!(ratio >= 0.5 && ratio <= 2.0)) return false;
        return Math.hypot(left.x - right.x, left.y - right.y) <= Math.max(lw, rw) * 5.0;
    }

    static Hint cropHint(Window window, double time, Mode mode, Hint localHint) {
        Hint base = hintAt(window, time, mode);
        if (mode == Mode.FIXED) return base;
        if (localHint != null && time - localHint.time <= (mode == Mode.MOVING ? 1.0 : 1.25)) return localHint;
        return base;
    }

    private static Hint hintAt(Window window, double time, Mode mode) {
        Hint best = null;
        double bestDelta = Double.POSITIVE_INFINITY;
        for (Hint hint : window.hints) {
            double delta = Math.abs(hint.time - time);
            if (delta <= 0.75 && delta < bestDelta) {
                best = hint;
                bestDelta = delta;
            }
        }
        if (best != null) return best;
        return mode == Mode.FIXED ? window.hint : null;
    }

    static Hint updateLocalHint(Hint previous, List<Detection> rims, double time, Hint reference) {
        Detection chosen = chooseRim(rims, reference != null ? reference : previous);
        if (chosen == null) return previous;
        if (previous == null) return new Hint(chosen.x, chosen.y, chosen.width, time);
        return new Hint(0.55 * previous.x + 0.45 * chosen.x,
                0.55 * previous.y + 0.45 * chosen.y,
                0.55 * previous.width + 0.45 * chosen.width, time);
    }

    private static Detection chooseRim(List<Detection> rims, Hint reference) {
        if (rims.isEmpty()) return null;
        if (reference != null) {
            double refW = Math.max(1.0, reference.width);
            Detection best = null;
            double bestDistance = Double.POSITIVE_INFINITY;
            for (Detection rim : rims) {
                double ratio = rim.width / refW;
                double distance = Math.hypot(rim.x - reference.x, rim.y - reference.y);
                if (ratio > 0.4 && ratio < 2.5 && distance < Math.max(2.5 * refW, 140.0) && distance < bestDistance) {
                    best = rim;
                    bestDistance = distance;
                }
            }
            if (best != null) return best;
        }
        Detection strongest = rims.get(0);
        for (Detection rim : rims) if (rim.score > strongest.score) strongest = rim;
        return strongest;
    }

    /** Square fixed-camera crop around the tracked hoop (vision.py _fixed_crop). */
    static Crop fixedCrop(int displayWidth, int displayHeight, Hint hint) {
        int minSide = Math.min(displayHeight, displayWidth);
        int side = Math.min(minSide, Math.max(320, (int) (hint.width * 12)));
        if (side >= minSide) side = minSide;
        side = Math.max(1, side);
        int centerX = (int) hint.x, centerY = (int) hint.y;
        int left = Math.max(0, Math.min(displayWidth - side, centerX - side / 2));
        int top = Math.max(0, Math.min(displayHeight - side, centerY - side / 2));
        return new Crop(left, top, side);
    }

    /** Final 1.38 s deduplication matching vision.py _deduplicate. */
    static List<Event> deduplicate(List<Event> events) {
        List<Event> sorted = new ArrayList<>(events);
        sorted.sort(Comparator.comparingDouble(Event::seconds));
        List<Event> result = new ArrayList<>();
        for (Event event : sorted) {
            if (!result.isEmpty() && event.seconds - result.get(result.size() - 1).seconds < 1.38) {
                if (event.score > result.get(result.size() - 1).score) {
                    result.set(result.size() - 1, event);
                }
                continue;
            }
            result.add(event);
        }
        return result;
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
