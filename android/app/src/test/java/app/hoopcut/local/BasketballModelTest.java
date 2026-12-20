package app.hoopcut.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.junit.Test;

/** Pure JVM checks for YOLOv8n output decoding: thresholds, letterbox unmap, NMS and rim offset. */
public class BasketballModelTest {
    // 1280x720 letterboxed to 640x360 with 140 rows of top padding.
    private static final YoloFrameInput.Geometry GEO =
            new YoloFrameInput.Geometry(1280, 720, 0.5f, 0, 140);

    private static float[][] blank(int anchors) {
        return new float[6][anchors];
    }

    private static void anchor(float[][] raw, int index, float cx, float cy, float w, float h,
                               float ball, float hoop) {
        raw[0][index] = cx;
        raw[1][index] = cy;
        raw[2][index] = w;
        raw[3][index] = h;
        raw[4][index] = ball;
        raw[5][index] = hoop;
    }

    @Test public void ballBoxIsUnletterboxedAndCenterAndDiameterRestored() {
        float[][] raw = blank(4);
        anchor(raw, 1, 320f, 320f, 100f, 100f, 0.30f, 0.01f);

        BasketballModel.Result result = BasketballModel.decodeOutput(raw, GEO, 0, 0);
        assertTrue(result.rims().isEmpty());
        assertEquals(1, result.balls().size());
        Shots.Detection ball = result.balls().get(0);
        assertEquals(640.0, ball.x(), 1e-3);
        assertEquals(360.0, ball.y(), 1e-3);
        assertEquals(200.0, ball.width(), 1e-3);
        assertEquals(0.30, ball.score(), 1e-6);
    }

    @Test public void hoopRimPlaneIsShiftedToTwentyTwoPercentAboveBoxCenter() {
        float[][] raw = blank(2);
        // Box y1=250, y2=350 in model pixels -> 220..420 in display pixels (height 200).
        anchor(raw, 0, 320f, 300f, 100f, 100f, 0.01f, 0.40f);

        BasketballModel.Result result = BasketballModel.decodeOutput(raw, GEO, 50, 30);
        assertTrue(result.balls().isEmpty());
        assertEquals(1, result.rims().size());
        Shots.Detection rim = result.rims().get(0);
        // y1=220, bh=200, rim plane y = 220 + 0.22 * 200 = 264, plus crop offsetY 30.
        assertEquals(640.0 + 50.0, rim.x(), 1e-3);
        assertEquals(264.0 + 30.0, rim.y(), 1e-3);
        assertEquals(200.0, rim.width(), 1e-3);
        assertEquals(0.40, rim.score(), 1e-6);
    }

    @Test public void classArgmaxAndThresholdsSelectOnlyWinningClass() {
        float[][] raw = blank(6);
        // ball 0.09 < 0.10 and hoop 0.07 < 0.08: rejected.
        anchor(raw, 0, 100f, 100f, 20f, 20f, 0.09f, 0.07f);
        // Exact thresholds are accepted (ball wins tie on equal scores).
        anchor(raw, 1, 150f, 150f, 20f, 20f, 0.10f, 0.10f);
        anchor(raw, 2, 250f, 150f, 20f, 20f, 0.0f, 0.08f);
        // Ball loses argmax to a stronger hoop score, hoop wins.
        anchor(raw, 3, 350f, 150f, 20f, 20f, 0.50f, 0.60f);
        // Ball beats hoop on argmax (0.20 >= 0.12) and is accepted as a ball.
        anchor(raw, 4, 450f, 150f, 20f, 20f, 0.20f, 0.12f);
        // Normal clear ball anchor.
        anchor(raw, 5, 500f, 250f, 20f, 20f, 0.5f, 0.01f);

        BasketballModel.Result result = BasketballModel.decodeOutput(raw, GEO, 0, 0);
        assertEquals(3, result.balls().size());
        assertEquals(2, result.rims().size());
        assertEquals(0.60, result.rims().get(0).score(), 1e-6);
        assertEquals(0.08, result.rims().get(1).score(), 1e-6);
    }

    @Test public void nmsSuppressesOverlapAboveSeventyPercentAndKeepsTopThree() {
        float[][] raw = blank(8);
        // Four near-identical boxes with descending scores: only the best survives NMS.
        anchor(raw, 0, 200f, 200f, 40f, 40f, 0.60f, 0f);
        anchor(raw, 1, 200f, 200f, 40f, 40f, 0.50f, 0f);
        anchor(raw, 2, 201f, 200f, 40f, 40f, 0.45f, 0f);
        anchor(raw, 3, 202f, 200f, 40f, 40f, 0.40f, 0f);
        // Separate boxes, only the top three overall are retained.
        anchor(raw, 4, 300f, 200f, 20f, 20f, 0.55f, 0f);
        anchor(raw, 5, 400f, 200f, 20f, 20f, 0.65f, 0f);
        anchor(raw, 6, 500f, 200f, 20f, 20f, 0.70f, 0f);

        BasketballModel.Result result = BasketballModel.decodeOutput(raw, GEO, 0, 0);
        assertEquals(3, result.balls().size());
        List<Shots.Detection> balls = result.balls();
        assertEquals(0.70, balls.get(0).score(), 1e-6);
        assertEquals(0.65, balls.get(1).score(), 1e-6);
        assertEquals(0.60, balls.get(2).score(), 1e-6);
    }
}
