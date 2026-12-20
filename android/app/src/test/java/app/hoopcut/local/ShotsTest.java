package app.hoopcut.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** Pure JVM regression tests for the Android YOLOv8n two-stage rules and fixed-time sampler. */
public class ShotsTest {
    private static final Shots.Detection RIM = new Shots.Detection(100.0, 100.0, 20.0, 0.9);

    private static Shots.Detection ball(double bx, double by, double score) {
        return new Shots.Detection(RIM.x() + bx * RIM.width(), RIM.y() + by * RIM.width(), 10.0, score);
    }

    private static Shots tracker(boolean collectSeeds, double period) {
        Shots tracker = new Shots(Shots.Mode.FIXED, period, collectSeeds);
        tracker.step(-2 * period, List.of(RIM), List.of());
        tracker.step(-period, List.of(RIM), List.of());
        return tracker;
    }

    private static void step(Shots tracker, double time, Shots.Detection... balls) {
        tracker.step(time, List.of(RIM), List.of(balls));
    }

    @Test public void shallowOffCenterCrossingAllowedForYolo() {
        Shots shots = tracker(false, 0.08);
        step(shots, 0.0, ball(0.20, -0.20, 0.7));
        step(shots, 0.08, ball(-0.45, 0.33, 0.82));
        assertEquals(1, shots.count());
        assertEquals(0.08 * 0.20 / 0.53, shots.events().get(0).seconds(), 0.006);
        assertTrue(shots.events().get(0).score() > 0.75);
    }

    @Test public void wideCurrentDriftStillRejected() {
        Shots shots = tracker(false, 0.08);
        step(shots, 0.0, ball(-0.02, -0.21, 0.7));
        step(shots, 0.08, ball(-0.56, 0.33, 0.82));
        assertEquals(0, shots.count());
    }

    @Test public void sampledAboveToBelowEmitsCenterEvent() {
        Shots shots = tracker(false, 0.12);
        step(shots, 0.0, ball(0.33, -0.50, 0.77));
        step(shots, 0.12, ball(-0.40, 0.66, 0.73));
        assertEquals(1, shots.count());
        assertEquals(0.12 * 0.50 / 1.16, shots.events().get(0).seconds(), 0.006);
    }

    @Test public void nearRimHoverUsesLongerPairingWindow() {
        Shots shots = tracker(false, 0.08);
        step(shots, 0.0, ball(0.82, -0.94, 0.75));
        step(shots, 0.25, ball(0.21, -0.05, 0.4));
        step(shots, 0.50, ball(0.17, -0.05, 0.7));
        step(shots, 0.75, ball(0.05, 0.63, 0.8));
        assertEquals(1, shots.count());
        assertEquals(0.75 * 0.94 / 1.57, shots.events().get(0).seconds(), 0.008);
        assertTrue(shots.events().get(0).score() > 0.74);
    }

    @Test public void netCaseShallowCentralCrossingAllowedAndOffCenterBlocked() {
        Shots central = tracker(false, 0.12);
        step(central, 0.0, ball(-0.10, -0.08, 0.2));
        step(central, 0.12, ball(0.43, 0.53, 0.6));
        assertEquals(1, central.count());
        assertEquals(0.12 * 0.08 / 0.61, central.events().get(0).seconds(), 0.006);

        Shots offCenter = tracker(false, 0.08);
        step(offCenter, 0.0, ball(0.20, -0.50, 0.8));
        step(offCenter, 0.08, ball(0.50, 0.50, 0.8));
        assertEquals(0, offCenter.count());
    }

    @Test public void rimPlaneHoverPointIsSkippedForOlderAbovePoint() {
        Shots shots = tracker(false, 0.12);
        step(shots, 0.0, ball(-0.83, -1.03, 0.8));
        step(shots, 0.12, ball(-0.01, -0.06, 0.25));
        step(shots, 0.25, ball(0.45, 0.45, 0.7));
        assertEquals(1, shots.count());
        assertEquals(0.25 * 1.03 / 1.48, shots.events().get(0).seconds(), 0.008);
    }

    @Test public void longPairGuardsRejectFarPreviousOrLateralEndpoint() {
        Shots farPrev = tracker(false, 0.08);
        step(farPrev, 0.0, ball(1.52, -0.90, 0.82));
        step(farPrev, 0.36, ball(1.20, -0.05, 0.2));
        step(farPrev, 0.71, ball(-0.09, 0.18, 0.13));
        assertEquals(0, farPrev.count());

        Shots lateral = tracker(false, 0.08);
        step(lateral, 0.0, ball(0.62, -0.45, 0.77));
        step(lateral, 0.36, ball(0.30, -0.03, 0.2));
        step(lateral, 0.71, ball(-0.52, 1.50, 0.8));
        assertEquals(0, lateral.count());
    }

    @Test public void backwardTimeGapCannotPair() {
        Shots shots = tracker(false, 0.08);
        step(shots, 0.60, ball(0.0, -0.50, 0.8));
        step(shots, 0.12, ball(0.0, 0.50, 0.8));
        assertEquals(0, shots.count());
    }

    @Test public void coarseHighBallSeedsPersistentTrueHoopOnly() {
        Shots coarse = new Shots(Shots.Mode.FIXED, 0.2, true);
        Shots.Detection realRim = new Shots.Detection(380.0, 129.0, 20.0, 0.8);
        coarse.step(-0.4, List.of(realRim), List.of());
        coarse.step(-0.2, List.of(realRim), List.of());
        Shots.Detection highBall = new Shots.Detection(380.0 - 1.15 * 20.0, 129.0 - 4.14 * 20.0, 10.0, 0.2);
        coarse.step(0.0, List.of(realRim), List.of(highBall));
        assertEquals(1, coarse.seeds().size());
        assertEquals(0.0, coarse.seeds().get(0).time(), 1e-9);
        List<Shots.Window> windows = coarse.windows(10.0);
        assertFalse(windows.isEmpty());
        Shots.Window window = windows.get(0);
        assertTrue(window.start <= 0.4 && window.end >= 0.4);
        assertEquals(380.0, window.hint.x(), 5.0);

        Shots noise = new Shots(Shots.Mode.FIXED, 0.2, true);
        Shots.Detection fake = new Shots.Detection(600.0, 200.0, 110.0, 0.1);
        Shots.Detection nearFake = new Shots.Detection(600.0, 220.0, 20.0, 0.5);
        noise.step(0.0, List.of(fake), List.of(nearFake));
        noise.step(0.2, List.of(fake), List.of(nearFake));
        assertEquals(0, noise.seeds().size());
    }

    @Test public void fixedTimeGridIsIndependentOfFrameRate() {
        double step = 0.08;
        double[] targets = new double[13];
        for (int i = 0; i < targets.length; i++) targets[i] = i * step;
        for (double fps : new double[]{24.0, 25.0, 30.0, 60.0}) {
            double halfFrame = 0.5 / fps;
            TimeGridSampler sampler = new TimeGridSampler(0.0, 1.0, step, halfFrame);
            List<Double> selected = new ArrayList<>();
            for (int i = 0; i < (int) fps + 2; i++) {
                double t = i / fps;
                if (sampler.accept(t)) selected.add(t);
            }
            assertEquals("fps=" + fps, targets.length, selected.size());
            for (int i = 0; i < targets.length; i++) {
                assertTrue("fps=" + fps, Math.abs(selected.get(i) - targets[i]) <= halfFrame + 1e-9);
            }
            if (fps == 24.0) {
                assertEquals(2 / 24.0, selected.get(1), 0.001);
            }
        }
    }

    @Test public void coarseFixedTimeGridAndFixedCrop() {
        double step = 0.2;
        for (double fps : new double[]{24.0, 25.0, 30.0, 60.0}) {
            double halfFrame = 0.5 / fps;
            TimeGridSampler sampler = new TimeGridSampler(0.0, 2.0, step, halfFrame);
            List<Double> selected = new ArrayList<>();
            for (int i = 0; i < (int) (2 * fps) + 2; i++) {
                if (sampler.accept(i / fps)) selected.add(i / fps);
            }
            assertEquals("fps=" + fps, 11, selected.size());
            for (int i = 0; i < 11; i++) {
                assertTrue(Math.abs(selected.get(i) - i * step) <= halfFrame + 1e-9);
            }
        }
        Shots.Crop crop = Shots.fixedCrop(720, 406, new Shots.Hint(380, 129, 20, 1.0));
        assertEquals(320, crop.size());
        assertEquals(220, crop.left());
        assertEquals(0, crop.top());
    }
}
