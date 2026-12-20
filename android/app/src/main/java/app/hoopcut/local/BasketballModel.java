package app.hoopcut.local;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** ONNX Runtime session for the bundled YOLOv8n ball/hoop model (640, NMS-free export). */
final class BasketballModel implements AutoCloseable {
    private static final String INPUT = "images";
    private static final String OUTPUT = "output0";
    private static final float BALL_THRESHOLD = 0.10f;
    private static final float HOOP_THRESHOLD = 0.08f;
    private static final float NMS_IOU = 0.70f;

    record Result(List<Shots.Detection> rims, List<Shots.Detection> balls) {}

    private static final class Box {
        float x1, y1, x2, y2, score;
        int label;
        Box(float x1, float y1, float x2, float y2, float score, int label) {
            this.x1 = x1; this.y1 = y1; this.x2 = x2; this.y2 = y2;
            this.score = score; this.label = label;
        }
        float area() { return Math.max(0f, x2 - x1) * Math.max(0f, y2 - y1); }
    }

    private final OrtEnvironment environment = OrtEnvironment.getEnvironment();
    private final OrtSession session;

    BasketballModel(String modelPath) throws OrtException {
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            int cores = Runtime.getRuntime().availableProcessors();
            options.setIntraOpNumThreads(Math.min(4, Math.max(1, cores)));
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            session = environment.createSession(modelPath, options);
        }
    }

    Result infer(YoloFrameInput input, YoloFrameInput.Geometry geometry,
                 int offsetX, int offsetY) throws OrtException {
        try (OnnxTensor tensor = OnnxTensor.createTensor(environment, input.pixels,
                new long[]{1, 3, YoloFrameInput.SIDE, YoloFrameInput.SIDE});
             OrtSession.Result result = session.run(Map.of(INPUT, tensor))) {
            float[][][] out = (float[][][]) result.get(OUTPUT).orElseThrow().getValue();
            return decodeOutput(out[0], geometry, offsetX, offsetY);
        }
    }

    /** Parse the YOLOv8n [4 + classes, anchors] output, apply class NMS and un-letterbox. */
    static Result decodeOutput(float[][] raw, YoloFrameInput.Geometry geometry,
                               int offsetX, int offsetY) {
        int count = raw[0].length;
        List<Box> ballBoxes = new ArrayList<>();
        List<Box> hoopBoxes = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            float ballScore = raw[4][i];
            float hoopScore = raw[5][i];
            // Same as argmax on class scores in vision.py: a class only counts if it wins argmax
            // and passes that class's threshold.
            boolean ballWins = ballScore >= hoopScore;
            int label = ballWins ? 0 : 1;
            float score = ballWins ? ballScore : hoopScore;
            float threshold = ballWins ? BALL_THRESHOLD : HOOP_THRESHOLD;
            if (!(score >= threshold)) continue;
            float cx = raw[0][i], cy = raw[1][i], w = raw[2][i], h = raw[3][i];
            if (!(w > 0 && h > 0)) continue;
            Box box = new Box(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f, score, label);
            if (box.x2 - box.x1 < 0.5f || box.y2 - box.y1 < 0.5f) continue;
            (ballWins ? ballBoxes : hoopBoxes).add(box);
        }

        List<Shots.Detection> rims = new ArrayList<>();
        for (Box box : nms(hoopBoxes, NMS_IOU)) {
            float x1 = clamp((box.x1 - geometry.padLeft()) / geometry.scale(), 0f, geometry.displayWidth());
            float y1 = clamp((box.y1 - geometry.padTop()) / geometry.scale(), 0f, geometry.displayHeight());
            float x2 = clamp((box.x2 - geometry.padLeft()) / geometry.scale(), 0f, geometry.displayWidth());
            float y2 = clamp((box.y2 - geometry.padTop()) / geometry.scale(), 0f, geometry.displayHeight());
            float bw = x2 - x1, bh = y2 - y1;
            if (bw < 2f || bh < 2f) continue;
            // BHE hoop boxes cover the whole hoop; the rim plane is 28% of the box height
            // above the box center (vision.py _yolo_objects).
            rims.add(new Shots.Detection((x1 + x2) / 2f + offsetX,
                    y1 + 0.22f * bh + offsetY, bw, box.score));
        }
        List<Shots.Detection> balls = new ArrayList<>();
        for (Box box : nms(ballBoxes, NMS_IOU)) {
            float x1 = clamp((box.x1 - geometry.padLeft()) / geometry.scale(), 0f, geometry.displayWidth());
            float y1 = clamp((box.y1 - geometry.padTop()) / geometry.scale(), 0f, geometry.displayHeight());
            float x2 = clamp((box.x2 - geometry.padLeft()) / geometry.scale(), 0f, geometry.displayWidth());
            float y2 = clamp((box.y2 - geometry.padTop()) / geometry.scale(), 0f, geometry.displayHeight());
            float bw = x2 - x1, bh = y2 - y1;
            if (bw < 2f || bh < 2f) continue;
            balls.add(new Shots.Detection((x1 + x2) / 2f + offsetX,
                    (y1 + y2) / 2f + offsetY, (bw + bh) / 2f, box.score));
        }
        return new Result(rims, balls);
    }

    private static List<Box> nms(List<Box> boxes, float iouThreshold) {
        boxes.sort(Comparator.comparingDouble((Box b) -> b.score).reversed());
        List<Box> kept = new ArrayList<>(3);
        for (Box box : boxes) {
            boolean suppressed = false;
            for (Box other : kept) {
                float ix1 = Math.max(box.x1, other.x1), iy1 = Math.max(box.y1, other.y1);
                float ix2 = Math.min(box.x2, other.x2), iy2 = Math.min(box.y2, other.y2);
                float inter = Math.max(0f, ix2 - ix1) * Math.max(0f, iy2 - iy1);
                float union = box.area() + other.area() - inter;
                if (union > 0 && inter / union > iouThreshold) {
                    suppressed = true;
                    break;
                }
            }
            if (!suppressed) {
                kept.add(box);
                if (kept.size() == 3) break;
            }
        }
        return kept;
    }

    private static float clamp(float value, float low, float high) {
        return Math.max(low, Math.min(high, value));
    }

    @Override public void close() throws OrtException {
        session.close();
    }
}
