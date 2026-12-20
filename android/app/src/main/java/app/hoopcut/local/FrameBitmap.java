package app.hoopcut.local;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaFormat;

import java.io.IOException;
import java.nio.ByteBuffer;

/**
 * Renders one cropped YUV420 decoder frame straight into a scaled ARGB_8888 Bitmap using the same
 * bilinear YUV->RGB conversion as FrameInput, with an optional brightness gain (0..256) for fades.
 */
final class FrameBitmap {
    private final int outW, outH;
    private final int[] pixels;
    private final Bitmap bitmap;
    private final int[] ax0, ax1, axw, ay0, ay1, ayw;
    private int srcW = -1, srcH = -1, srcLeft, srcTop, cachedRot = -1;

    FrameBitmap(int outW, int outH) {
        this.outW = outW;
        this.outH = outH;
        pixels = new int[outW * outH];
        bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        int max = Math.max(outW, outH);
        ax0 = new int[max];
        ax1 = new int[max];
        axw = new int[max];
        ay0 = new int[max];
        ay1 = new int[max];
        ayw = new int[max];
    }

    Bitmap bitmap() {
        return bitmap;
    }

    /** @param brightness 256 = unchanged, 0 = black. */
    Bitmap render(Image image, int rotation, MediaFormat format, int brightness) throws IOException {
        Rect area = image.getCropRect();
        Image.Plane[] planes = image.getPlanes();
        if (planes == null || planes.length < 3) throw new IOException("解码帧格式不受支持");
        int standard = format.getInteger(MediaFormat.KEY_COLOR_STANDARD, 0);
        boolean rec709 = standard == MediaFormat.COLOR_STANDARD_BT709
                || (standard == 0 && Math.max(area.width(), area.height()) >= 720);
        boolean fullRange = format.getInteger(MediaFormat.KEY_COLOR_RANGE, 0) == MediaFormat.COLOR_RANGE_FULL;
        FrameInput.Plane yPlane = new FrameInput.Plane(planes[0].getBuffer(), planes[0].getRowStride(), planes[0].getPixelStride());
        FrameInput.Plane uPlane = new FrameInput.Plane(planes[1].getBuffer(), planes[1].getRowStride(), planes[1].getPixelStride());
        FrameInput.Plane vPlane = new FrameInput.Plane(planes[2].getBuffer(), planes[2].getRowStride(), planes[2].getPixelStride());
        return renderPlanes(yPlane, uPlane, vPlane, area.left, area.top, area.width(), area.height(),
                rotation, rec709, fullRange, brightness);
    }

    Bitmap renderPlanes(FrameInput.Plane yPlane, FrameInput.Plane uPlane, FrameInput.Plane vPlane,
                        int left, int top, int width, int height, int rotation,
                        boolean rec709, boolean fullRange, int brightness) {
        int rot = ((rotation % 360) + 360) % 360;
        boolean sideways = rot == 90 || rot == 270;
        if (width != srcW || height != srcH || left != srcLeft || top != srcTop || rot != cachedRot) {
            srcW = width;
            srcH = height;
            srcLeft = left;
            srcTop = top;
            cachedRot = rot;
            boolean reverseX, reverseY;
            switch (rot) {
                case 90 -> { reverseX = false; reverseY = true; }
                case 180 -> { reverseX = true; reverseY = true; }
                case 270 -> { reverseX = true; reverseY = false; }
                default -> { reverseX = false; reverseY = false; }
            }
            buildAxis(ax0, ax1, axw, sideways ? outH : outW, srcW, reverseX);
            buildAxis(ay0, ay1, ayw, sideways ? outW : outH, srcH, reverseY);
        }
        int rr = fullRange ? (rec709 ? 403 : 359) : (rec709 ? 459 : 409);
        int ug = fullRange ? (rec709 ? 48 : 88) : (rec709 ? 55 : 100);
        int vg = fullRange ? (rec709 ? 120 : 183) : (rec709 ? 136 : 208);
        int bb = fullRange ? (rec709 ? 475 : 454) : (rec709 ? 541 : 516);
        int mult = fullRange ? 256 : 298;
        int offset = fullRange ? 0 : 16;
        int gain = Math.max(0, Math.min(256, brightness));

        if (!sideways) {
            for (int row = 0; row < outH; row++) {
                int y0 = ay0[row], y1 = ay1[row], wy = ayw[row], w0y = 256 - wy;
                int sy0 = top + y0, sy1 = top + y1;
                int cy0 = sy0 >> 1, cy1 = sy1 >> 1;
                int base = row * outW;
                for (int col = 0; col < outW; col++) {
                    int x0 = ax0[col], x1 = ax1[col], wx = axw[col], w0x = 256 - wx;
                    int sx0 = left + x0, sx1 = left + x1;
                    int cx0 = sx0 >> 1, cx1 = sx1 >> 1;
                    int w00 = w0x * w0y, w01 = wx * w0y, w10 = w0x * wy, w11 = wx * wy;
                    int y = (yPlane.read(sx0, sy0) * w00 + yPlane.read(sx1, sy0) * w01
                            + yPlane.read(sx0, sy1) * w10 + yPlane.read(sx1, sy1) * w11 + 32768) >> 16;
                    int u = (uPlane.read(cx0, cy0) * w00 + uPlane.read(cx1, cy0) * w01
                            + uPlane.read(cx0, cy1) * w10 + uPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    int v = (vPlane.read(cx0, cy0) * w00 + vPlane.read(cx1, cy0) * w01
                            + vPlane.read(cx0, cy1) * w10 + vPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    writePixel(base + col, y, u, v, rr, ug, vg, bb, mult, offset, gain);
                }
            }
        } else {
            for (int row = 0; row < outH; row++) {
                int x0 = ax0[row], x1 = ax1[row], wx = axw[row], w0x = 256 - wx;
                int sx0 = left + x0, sx1 = left + x1;
                int cx0 = sx0 >> 1, cx1 = sx1 >> 1;
                int base = row * outW;
                for (int col = 0; col < outW; col++) {
                    int y0 = ay0[col], y1 = ay1[col], wy = ayw[col], w0y = 256 - wy;
                    int sy0 = top + y0, sy1 = top + y1;
                    int cy0 = sy0 >> 1, cy1 = sy1 >> 1;
                    int w00 = w0x * w0y, w01 = wx * w0y, w10 = w0x * wy, w11 = wx * wy;
                    int y = (yPlane.read(sx0, sy0) * w00 + yPlane.read(sx1, sy0) * w01
                            + yPlane.read(sx0, sy1) * w10 + yPlane.read(sx1, sy1) * w11 + 32768) >> 16;
                    int u = (uPlane.read(cx0, cy0) * w00 + uPlane.read(cx1, cy0) * w01
                            + uPlane.read(cx0, cy1) * w10 + uPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    int v = (vPlane.read(cx0, cy0) * w00 + vPlane.read(cx1, cy0) * w01
                            + vPlane.read(cx0, cy1) * w10 + vPlane.read(cx1, cy1) * w11 + 32768) >> 16;
                    writePixel(base + col, y, u, v, rr, ug, vg, bb, mult, offset, gain);
                }
            }
        }
        bitmap.setPixels(pixels, 0, outW, 0, 0, outW, outH);
        return bitmap;
    }

    private static void buildAxis(int[] i0, int[] i1, int[] w1, int samples, int srcLen, boolean reverse) {
        for (int k = 0; k < samples; k++) {
            double t = (k + 0.5) * srcLen / (double) samples - 0.5;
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

    private void writePixel(int k, int y, int u, int v, int rr, int ug, int vg, int bb, int mult, int offset, int gain) {
        int du = u - 128, dv = v - 128;
        int luminance = mult * (y - offset);
        int r = clamp((luminance + rr * dv + 128) >> 8);
        int g = clamp((luminance - ug * du - vg * dv + 128) >> 8);
        int b = clamp((luminance + bb * du + 128) >> 8);
        if (gain < 256) {
            r = (r * gain) >> 8;
            g = (g * gain) >> 8;
            b = (b * gain) >> 8;
        }
        pixels[k] = 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }
}
