package app.hoopcut.local;

import static org.junit.Assert.assertEquals;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import org.junit.Test;

/** Pure JVM checks for YOLOv8n letterbox geometry, padding and normalization. */
public class YoloFrameInputTest {
    private static FrameInput.Plane plane(int width, int height, int value) {
        ByteBuffer buffer = ByteBuffer.allocate(width * height);
        for (int i = 0; i < width * height; i++) buffer.put(i, (byte) value);
        return new FrameInput.Plane(buffer, width, 1);
    }

    private static YoloFrameInput.Geometry packGray(YoloFrameInput input, int width, int height, int rotation) {
        FrameInput.Plane y = plane(width, height, 16);          // limited-range black
        FrameInput.Plane u = plane(width / 2, height / 2, 128);
        FrameInput.Plane v = plane(width / 2, height / 2, 128);
        return input.pack(y, u, v, 0, 0, width, height, rotation, true, false, input.pixels);
    }

    @Test public void landscapeFullFrameLetterboxesTo640By360WithVerticalPadding() {
        YoloFrameInput input = new YoloFrameInput();
        YoloFrameInput.Geometry g = packGray(input, 1280, 720, 0);
        assertEquals(1280, g.displayWidth());
        assertEquals(720, g.displayHeight());
        assertEquals(0.5f, g.scale(), 1e-6f);
        assertEquals(0, g.padLeft());
        assertEquals(140, g.padTop());
        FloatBuffer px = input.pixels;
        float pad = 114f / 255f;
        assertEquals(pad, px.get(0), 1e-6f);                         // top-left padding
        assertEquals(pad, px.get(640 * 640 + 0), 1e-6f);            // green channel padding
        assertEquals(pad, px.get(2 * 640 * 640 + 0), 1e-6f);        // blue channel padding
        assertEquals(0f, px.get(320 * 640 + 320), 1e-5f);           // interior black pixel (row 140..499)
        assertEquals(0f, px.get(640 * 640 + 320 * 640 + 320), 1e-5f);
        assertEquals(pad, px.get(500 * 640 + 320), 1e-6f);          // bottom padding row
    }

    @Test public void portraitCropLetterboxesHorizontally() {
        YoloFrameInput input = new YoloFrameInput();
        YoloFrameInput.Geometry g = packGray(input, 720, 1280, 0);
        assertEquals(720, g.displayWidth());
        assertEquals(1280, g.displayHeight());
        assertEquals(0.5f, g.scale(), 1e-6f);
        assertEquals(140, g.padLeft());
        assertEquals(0, g.padTop());
        FloatBuffer px = input.pixels;
        float pad = 114f / 255f;
        assertEquals(pad, px.get(100 * 640 + 100), 1e-6f);
        assertEquals(0f, px.get(320 * 640 + 320), 1e-5f);
        assertEquals(pad, px.get(320 * 640 + 500), 1e-6f);
    }

    @Test public void rotation90SwapsDisplayDimensionsAndPadding() {
        YoloFrameInput input = new YoloFrameInput();
        YoloFrameInput.Geometry g = packGray(input, 1280, 720, 90);
        // Raw 1280x720 rotated 90 becomes 720 wide x 1280 high -> horizontal padding.
        assertEquals(720, g.displayWidth());
        assertEquals(1280, g.displayHeight());
        assertEquals(0.5f, g.scale(), 1e-6f);
        assertEquals(140, g.padLeft());
        assertEquals(0, g.padTop());
        FloatBuffer px = input.pixels;
        assertEquals(114f / 255f, px.get(0), 1e-6f);
        assertEquals(0f, px.get(320 * 640 + 320), 1e-5f);
    }
}
