package app.hoopcut.local;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Arrays;

/**
 * YOLOv8n preprocessing: YUV420 (planar or semi-planar) → RGB → letterbox to 640×640
 * with 114 padding → NCHW float / 255. This mirrors vision.py _yolo_input() and
 * FrameInput's bilinear YUV conversion; coordinates stay in display orientation.
 */
final class YoloFrameInput {
    static final int SIDE = 640;
    private static final float PAD = 114f / 255f;
    private static final float[] LEVEL = new float[256];

    static {
        for (int i = 0; i < 256; i++) LEVEL[i] = i / 255f;
    }

    record Geometry(int displayWidth, int displayHeight, float scale, int padLeft, int padTop) {}

    final FloatBuffer pixels = ByteBuffer.allocateDirect(3 * SIDE * SIDE * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final float[] tensor = new float[3 * SIDE * SIDE];

    private int lastLeft = Integer.MIN_VALUE, lastTop, lastWidth, lastHeight, lastRotation = -1;
    private boolean lastRec709, lastFull;

    private int displayWidth, displayHeight, resizedWidth, resizedHeight, padLeft, padTop;
    private float scale = 1f;
    // Source-axis tables. For non-sideways: ax maps display columns, ay maps rows.
    // For sideways (90/270): ax maps display rows to source x, ay maps display columns to source y.
    private int[] ax0 = new int[0], ax1 = new int[0], axw = new int[0];
    private int[] ay0 = new int[0], ay1 = new int[0], ayw = new int[0];

    Geometry pack(FrameInput.Plane yPlane, FrameInput.Plane uPlane, FrameInput.Plane vPlane,
                  int left, int top, int width, int height, int rotation,
                  boolean rec709, boolean fullRange, FloatBuffer output) {
        int rot = ((rotation % 360) + 360) % 360;
        if (left != lastLeft || top != lastTop || width != lastWidth || height != lastHeight
                || rot != lastRotation || rec709 != lastRec709 || fullRange != lastFull) {
            buildGeometry(left, top, width, height, rot, rec709, fullRange);
            lastLeft = left;
            lastTop = top;
            lastWidth = width;
            lastHeight = height;
            lastRotation = rot;
            lastRec709 = rec709;
            lastFull = fullRange;
        }

        boolean sideways = rot == 90 || rot == 270;
        boolean reverseX, reverseY;
        switch (rot) {
            case 90 -> { reverseX = false; reverseY = true; }
            case 180 -> { reverseX = true; reverseY = true; }
            case 270 -> { reverseX = true; reverseY = false; }
            default -> { reverseX = false; reverseY = false; }
        }
        int rr = fullRange ? (rec709 ? 403 : 359) : (rec709 ? 459 : 409);
        int ug = fullRange ? (rec709 ? 48 : 88) : (rec709 ? 55 : 100);
        int vg = fullRange ? (rec709 ? 120 : 183) : (rec709 ? 136 : 208);
        int bb = fullRange ? (rec709 ? 475 : 454) : (rec709 ? 541 : 516);
        int mult = fullRange ? 256 : 298;
        int offset = fullRange ? 0 : 16;

        Arrays.fill(tensor, PAD);
        // Axis tables are built for output grid [0..resizedWidth/Height); convert to
        // output coordinates by adding padLeft/padTop.
        if (!sideways) {
            for (int ry = 0; ry < resizedHeight; ry++) {
                int sy0 = top + ay0[ry], sy1 = top + ay1[ry];
                int wy = ayw[ry], w0y = 256 - wy;
                int cy0 = sy0 >> 1, cy1 = sy1 >> 1;
                int base = (padTop + ry) * SIDE + padLeft;
                for (int rx = 0; rx < resizedWidth; rx++) {
                    int sx0 = left + ax0[rx], sx1 = left + ax1[rx];
                    int wx = axw[rx], w0x = 256 - wx;
                    int cx0 = sx0 >> 1, cx1 = sx1 >> 1;
                    int w00 = w0x * w0y, w01 = wx * w0y, w10 = w0x * wy, w11 = wx * wy;
                    int y = (yPlane.read(sx0, sy0) * w00 + yPlane.read(sx1, sy0) * w01
                            + yPlane.read(sx0, sy1) * w10 + yPlane.read(sx1, sy1) * w11 + 32768) >> 16;
                    int u = (uPlane.read(cx0, cy0) * w00 + uPlane.read(cx1, cy0) * w01
                            + uPlane.read(cx0, cy1) * w10 + uPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    int v = (vPlane.read(cx0, cy0) * w00 + vPlane.read(cx1, cy0) * w01
                            + vPlane.read(cx0, cy1) * w10 + vPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    writePixel(base + rx, y, u, v, rr, ug, vg, bb, mult, offset);
                }
            }
        } else {
            // Sideways: display rows map to source x (ax) and display columns map to source y (ay).
            for (int ry = 0; ry < resizedHeight; ry++) {
                int sx0 = left + ax0[ry], sx1 = left + ax1[ry];
                int wx = axw[ry], w0x = 256 - wx;
                int cx0 = sx0 >> 1, cx1 = sx1 >> 1;
                int base = (padTop + ry) * SIDE + padLeft;
                for (int rx = 0; rx < resizedWidth; rx++) {
                    int sy0 = top + ay0[rx], sy1 = top + ay1[rx];
                    int wy = ayw[rx], w0y = 256 - wy;
                    int cy0 = sy0 >> 1, cy1 = sy1 >> 1;
                    int w00 = w0x * w0y, w01 = wx * w0y, w10 = w0x * wy, w11 = wx * wy;
                    int y = (yPlane.read(sx0, sy0) * w00 + yPlane.read(sx1, sy0) * w01
                            + yPlane.read(sx0, sy1) * w10 + yPlane.read(sx1, sy1) * w11 + 32768) >> 16;
                    int u = (uPlane.read(cx0, cy0) * w00 + uPlane.read(cx1, cy0) * w01
                            + uPlane.read(cx0, cy1) * w10 + uPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    int v = (vPlane.read(cx0, cy0) * w00 + vPlane.read(cx1, cy0) * w01
                            + vPlane.read(cx0, cy1) * w10 + vPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    writePixel(base + rx, y, u, v, rr, ug, vg, bb, mult, offset);
                }
            }
        }
        output.clear();
        output.put(tensor);
        output.flip();
        return new Geometry(displayWidth, displayHeight, scale, padLeft, padTop);
    }

    private void buildGeometry(int left, int top, int width, int height, int rotation,
                               boolean rec709, boolean fullRange) {
        boolean sideways = rotation == 90 || rotation == 270;
        boolean reverseX, reverseY;
        switch (rotation) {
            case 90 -> { reverseX = false; reverseY = true; }
            case 180 -> { reverseX = true; reverseY = true; }
            case 270 -> { reverseX = true; reverseY = false; }
            default -> { reverseX = false; reverseY = false; }
        }
        displayWidth = sideways ? height : width;
        displayHeight = sideways ? width : height;
        scale = Math.min(SIDE / (float) displayWidth, SIDE / (float) displayHeight);
        resizedWidth = Math.max(1, Math.round(displayWidth * scale));
        resizedHeight = Math.max(1, Math.round(displayHeight * scale));
        int horizontal = SIDE - resizedWidth;
        int vertical = SIDE - resizedHeight;
        // Same padding arithmetic as vision.py _yolo_input (round(x/2 - .1) / round(x/2 + .1)).
        padLeft = Math.round(horizontal / 2f - .1f);
        padLeft = Math.max(0, Math.min(horizontal, padLeft));
        padTop = Math.round(vertical / 2f - .1f);
        padTop = Math.max(0, Math.min(vertical, padTop));
        if (!sideways) {
            ax0 = new int[resizedWidth]; ax1 = new int[resizedWidth]; axw = new int[resizedWidth];
            ay0 = new int[resizedHeight]; ay1 = new int[resizedHeight]; ayw = new int[resizedHeight];
            buildAxis(ax0, ax1, axw, resizedWidth, width, reverseX);
            buildAxis(ay0, ay1, ayw, resizedHeight, height, reverseY);
        } else {
            ax0 = new int[resizedHeight]; ax1 = new int[resizedHeight]; axw = new int[resizedHeight];
            ay0 = new int[resizedWidth]; ay1 = new int[resizedWidth]; ayw = new int[resizedWidth];
            buildAxis(ax0, ax1, axw, resizedHeight, width, reverseX);
            buildAxis(ay0, ay1, ayw, resizedWidth, height, reverseY);
        }
    }

    private static void buildAxis(int[] i0, int[] i1, int[] w1, int outLen, int srcLen, boolean reverse) {
        for (int k = 0; k < outLen; k++) {
            double t = (k + 0.5) * srcLen / (double) outLen - 0.5;
            if (reverse) t = (srcLen - 1) - t;
            if (t < 0) t = 0;
            if (t > srcLen - 1) t = srcLen - 1;
            int a = (int) Math.floor(t);
            int b = Math.min(a + 1, srcLen - 1);
            int weight = (int) Math.round((t - a) * 256.0);
            if (b == a) weight = 0;
            i0[k] = a;
            i1[k] = b;
            w1[k] = weight;
        }
    }

    private void writePixel(int k, int y, int u, int v, int rr, int ug, int vg, int bb, int mult, int offset) {
        int du = u - 128, dv = v - 128;
        int luminance = mult * (y - offset);
        tensor[k] = LEVEL[clamp((luminance + rr * dv + 128) >> 8)];
        tensor[SIDE * SIDE + k] = LEVEL[clamp((luminance - ug * du - vg * dv + 128) >> 8)];
        tensor[2 * SIDE * SIDE + k] = LEVEL[clamp((luminance + bb * du + 128) >> 8)];
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }
}
