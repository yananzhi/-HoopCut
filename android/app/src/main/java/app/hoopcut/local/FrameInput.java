package app.hoopcut.local;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * Converts one cropped decoder frame (YUV420 flexible: planar or semi-planar) to the model's
 * normalized RGB NCHW tensor. Sampling is bilinear in source space (matching OpenCV's resize used
 * by the desktop edition far better than nearest-neighbour sampling), and coordinates stay in
 * display orientation.
 */
final class FrameInput {
    static final int SIDE = 640;
    private static final int PLANE_SIZE = SIDE * SIDE;
    private static final float[][] RGB = new float[3][256];

    static {
        float[] means = {0.485f, 0.456f, 0.406f};
        float[] deviations = {0.229f, 0.224f, 0.225f};
        for (int channel = 0; channel < 3; channel++) {
            for (int value = 0; value < 256; value++) {
                RGB[channel][value] = (value / 255f - means[channel]) / deviations[channel];
            }
        }
    }

    record Plane(ByteBuffer data, int rowStride, int pixelStride) {
        int read(int x, int y) {
            return data.get(data.position() + y * rowStride + x * pixelStride) & 255;
        }
    }

    private final float[] tensor = new float[3 * PLANE_SIZE];
    // Source-axis sampling tables: index pair (i0, i1) and the weight (0..256) of i1.
    private final int[] ax0 = new int[SIDE], ax1 = new int[SIDE], axw = new int[SIDE];
    private final int[] ay0 = new int[SIDE], ay1 = new int[SIDE], ayw = new int[SIDE];

    void pack(Plane yPlane, Plane uPlane, Plane vPlane,
              int left, int top, int width, int height, int rotation,
              boolean rec709, boolean fullRange, FloatBuffer output) {
        int rot = ((rotation % 360) + 360) % 360;
        boolean sideways = rot == 90 || rot == 270;
        boolean reverseX, reverseY;
        switch (rot) {
            case 90 -> { reverseX = false; reverseY = true; }
            case 180 -> { reverseX = true; reverseY = true; }
            case 270 -> { reverseX = true; reverseY = false; }
            default -> { reverseX = false; reverseY = false; }
        }
        buildAxis(ax0, ax1, axw, width, reverseX);
        buildAxis(ay0, ay1, ayw, height, reverseY);

        int rr = fullRange ? (rec709 ? 403 : 359) : (rec709 ? 459 : 409);
        int ug = fullRange ? (rec709 ? 48 : 88) : (rec709 ? 55 : 100);
        int vg = fullRange ? (rec709 ? 120 : 183) : (rec709 ? 136 : 208);
        int bb = fullRange ? (rec709 ? 475 : 454) : (rec709 ? 541 : 516);
        int mult = fullRange ? 256 : 298;
        int offset = fullRange ? 0 : 16;

        if (!sideways) {
            // Source x is sampled along output columns, source y along output rows.
            for (int row = 0; row < SIDE; row++) {
                int y0 = ay0[row], y1 = ay1[row];
                int wy = ayw[row], w0y = 256 - wy;
                int sy0 = top + y0, sy1 = top + y1;
                int cy0 = sy0 >> 1, cy1 = sy1 >> 1;
                int base = row * SIDE;
                for (int col = 0; col < SIDE; col++) {
                    int x0 = ax0[col], x1 = ax1[col];
                    int wx = axw[col], w0x = 256 - wx;
                    int sx0 = left + x0, sx1 = left + x1;
                    int cx0 = sx0 >> 1, cx1 = sx1 >> 1;
                    int w00 = w0x * w0y, w01 = wx * w0y, w10 = w0x * wy, w11 = wx * wy;
                    int y = (yPlane.read(sx0, sy0) * w00 + yPlane.read(sx1, sy0) * w01
                            + yPlane.read(sx0, sy1) * w10 + yPlane.read(sx1, sy1) * w11 + 32768) >> 16;
                    int u = (uPlane.read(cx0, cy0) * w00 + uPlane.read(cx1, cy0) * w01
                            + uPlane.read(cx0, cy1) * w10 + uPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    int v = (vPlane.read(cx0, cy0) * w00 + vPlane.read(cx1, cy0) * w01
                            + vPlane.read(cx0, cy1) * w10 + vPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    writePixel(base + col, y, u, v, rr, ug, vg, bb, mult, offset);
                }
            }
        } else {
            // Rotated output: source x is sampled along output rows, source y along output columns.
            for (int row = 0; row < SIDE; row++) {
                int x0 = ax0[row], x1 = ax1[row];
                int wx = axw[row], w0x = 256 - wx;
                int sx0 = left + x0, sx1 = left + x1;
                int cx0 = sx0 >> 1, cx1 = sx1 >> 1;
                int base = row * SIDE;
                for (int col = 0; col < SIDE; col++) {
                    int y0 = ay0[col], y1 = ay1[col];
                    int wy = ayw[col], w0y = 256 - wy;
                    int sy0 = top + y0, sy1 = top + y1;
                    int cy0 = sy0 >> 1, cy1 = sy1 >> 1;
                    int w00 = w0x * w0y, w01 = wx * w0y, w10 = w0x * wy, w11 = wx * wy;
                    int y = (yPlane.read(sx0, sy0) * w00 + yPlane.read(sx1, sy0) * w01
                            + yPlane.read(sx0, sy1) * w10 + yPlane.read(sx1, sy1) * w11 + 32768) >> 16;
                    int u = (uPlane.read(cx0, cy0) * w00 + uPlane.read(cx1, cy0) * w01
                            + uPlane.read(cx0, cy1) * w10 + uPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    int v = (vPlane.read(cx0, cy0) * w00 + vPlane.read(cx1, cy0) * w01
                            + vPlane.read(cx0, cy1) * w10 + vPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    writePixel(base + col, y, u, v, rr, ug, vg, bb, mult, offset);
                }
            }
        }
        output.clear();
        output.put(tensor);
        output.flip();
    }

    private static void buildAxis(int[] i0, int[] i1, int[] w1, int srcLen, boolean reverse) {
        for (int k = 0; k < SIDE; k++) {
            double t = (k + 0.5) * srcLen / (double) SIDE - 0.5;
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
        tensor[k] = RGB[0][clamp((luminance + rr * dv + 128) >> 8)];
        tensor[PLANE_SIZE + k] = RGB[1][clamp((luminance - ug * du - vg * dv + 128) >> 8)];
        tensor[2 * PLANE_SIZE + k] = RGB[2][clamp((luminance + bb * du + 128) >> 8)];
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }
}
