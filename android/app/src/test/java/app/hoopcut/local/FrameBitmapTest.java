package app.hoopcut.local;

import static org.junit.Assert.assertEquals;

import android.graphics.Bitmap;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.nio.ByteBuffer;

/** Checks FrameBitmap's scaled bilinear YUV->ARGB conversion against precomputed reference pixels. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FrameBitmapTest {
    // W, H, left, top, rot, rec709, full, outW, outH, gain
    private static final int[][] CASES = {
            {96, 64, 0, 0, 0, 1, 0, 48, 32, 256},
            {96, 64, 0, 0, 90, 1, 0, 32, 48, 128},
            {50, 34, 4, 2, 270, 0, 1, 40, 30, 64},
            {40, 22, 0, 0, 180, 1, 1, 64, 36, 0},
            {30, 60, 0, 0, 0, 0, 0, 21, 42, 200},
    };
    // ARGB at (0,0), (0,outW-1), (outH-1,0), (outH-1,outW-1), (outH/2,outW/2), (outH/3,outW*2/3).
    private static final long[][] EXPECTED = {
            {0xFF005400L, 0xFFBCFCFFL, 0xFF00FF6FL, 0xFF8288FFL, 0xFF91EFFFL, 0xFF85F0FFL},
            {0xFF007F37L, 0xFF002A00L, 0xFF41447FL, 0xFF5E7E7FL, 0xFF2D767FL, 0xFF12153EL},
            {0xFF000D00L, 0xFF122100L, 0xFF002300L, 0xFF000A24L, 0xFF000E0CL, 0xFF2B0935L},
            {0xFF000000L, 0xFF000000L, 0xFF000000L, 0xFF000000L, 0xFF000000L, 0xFF000000L},
            {0xFF006C00L, 0xFFB96E00L, 0xFFC74F1AL, 0xFF4B0E00L, 0xFF00166BL, 0xFF61C7C7L},
    };

    @Test public void matchesReferencePixelsForPlanarAndSemiPlanarFrames() {
        for (int c = 0; c < CASES.length; c++) {
            int[] cs = CASES[c];
            int width = cs[0], height = cs[1], left = cs[2], top = cs[3], rot = cs[4];
            boolean rec709 = cs[5] == 1, full = cs[6] == 1;
            int outW = cs[7], outH = cs[8], gain = cs[9];
            int fullW = left + width, fullH = top + height, chromaW = (fullW + 1) / 2, chromaH = (fullH + 1) / 2;
            int[] yPix = new int[fullH * fullW], uPix = new int[chromaH * chromaW], vPix = new int[chromaH * chromaW];
            for (int y = 0; y < fullH; y++) for (int x = 0; x < fullW; x++) yPix[y * fullW + x] = (x * 5 + y * 7 + (x * y) % 13) & 255;
            for (int y = 0; y < chromaH; y++) for (int x = 0; x < chromaW; x++) {
                uPix[y * chromaW + x] = (x * 3 + y * 11 + (x * y) % 7) & 255;
                vPix[y * chromaW + x] = (x * 13 + y * 17 + (x * y) % 5) & 255;
            }
            for (int semi = 0; semi <= 1; semi++) {
                ByteBuffer yBuf = ByteBuffer.allocateDirect(fullW * fullH);
                for (int i = 0; i < yPix.length; i++) yBuf.put(i, (byte) yPix[i]);
                FrameInput.Plane yPlane = new FrameInput.Plane(yBuf, fullW, 1);
                FrameInput.Plane uPlane, vPlane;
                if (semi == 0) {
                    ByteBuffer uBuf = ByteBuffer.allocateDirect(chromaW * chromaH), vBuf = ByteBuffer.allocateDirect(chromaW * chromaH);
                    for (int i = 0; i < uPix.length; i++) { uBuf.put(i, (byte) uPix[i]); vBuf.put(i, (byte) vPix[i]); }
                    uPlane = new FrameInput.Plane(uBuf, chromaW, 1);
                    vPlane = new FrameInput.Plane(vBuf, chromaW, 1);
                } else {
                    int stride = chromaW * 2, size = (chromaH - 1) * stride + chromaW * 2 + 8;
                    ByteBuffer uBuf = ByteBuffer.allocateDirect(size), vBuf = ByteBuffer.allocateDirect(size);
                    for (int y = 0; y < chromaH; y++) for (int x = 0; x < chromaW; x++) {
                        uBuf.put(y * stride + x * 2, (byte) uPix[y * chromaW + x]);
                        vBuf.put(y * stride + x * 2, (byte) vPix[y * chromaW + x]);
                    }
                    uPlane = new FrameInput.Plane(uBuf, stride, 2);
                    vPlane = new FrameInput.Plane(vBuf, stride, 2);
                }
                FrameBitmap frame = new FrameBitmap(outW, outH);
                Bitmap bitmap = frame.renderPlanes(yPlane, uPlane, vPlane, left, top, width, height, rot, rec709, full, gain);
                assertEquals(outW, bitmap.getWidth());
                assertEquals(outH, bitmap.getHeight());
                int[] got = new int[outW * outH];
                bitmap.getPixels(got, 0, outW, 0, 0, outW, outH);
                int[][] points = {{0, 0}, {0, outW - 1}, {outH - 1, 0}, {outH - 1, outW - 1}, {outH / 2, outW / 2}, {outH / 3, outW * 2 / 3}};
                for (int p = 0; p < points.length; p++) {
                    long actual = got[points[p][0] * outW + points[p][1]] & 0xFFFFFFFFL;
                    assertEquals("case " + c + " semi=" + semi + " point " + p, EXPECTED[c][p], actual);
                }
            }
        }
    }
}
