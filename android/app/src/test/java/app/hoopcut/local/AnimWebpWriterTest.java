package app.hoopcut.local;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;

/** Verifies the hand-written animated WebP container against real libwebp frame payloads. */
public class AnimWebpWriterTest {
    // 32x24 lossy single-frame WebP files produced by FFmpeg's libwebp encoder.
    private static final String RED = "UklGRkwAAABXRUJQVlA4IEAAAABQAwCdASogABgAPpFCnEolo6KhqAgAsBIJZQDGqoAAQFEcAAD+7tPf/uOwN14t//ucD/ucD/ucD+NspCdnCgAA";
    private static final String BLUE = "UklGRkoAAABXRUJQVlA4ID4AAAAQAwCdASogABgAPpFCnEolo6KhqAgAsBIJZQDMHBapagAA/vVYv/+5wP/9nA//2cD+Ov9eqWuTjgLLeAAAAA==";

    private static int le32(byte[] d, int p) {
        return (d[p] & 255) | ((d[p + 1] & 255) << 8) | ((d[p + 2] & 255) << 16) | ((d[p + 3] & 255) << 24);
    }

    private static int le24(byte[] d, int p) {
        return (d[p] & 255) | ((d[p + 1] & 255) << 8) | ((d[p + 2] & 255) << 16);
    }

    private static int le16(byte[] d, int p) {
        return (d[p] & 255) | ((d[p + 1] & 255) << 8);
    }

    private static String fourcc(byte[] d, int p) {
        return new String(d, p, 4, StandardCharsets.US_ASCII);
    }

    @Test public void writesValidAnimatedWebpContainer() throws Exception {
        byte[] red = AnimWebpWriter.extractFrameChunk(Base64.getDecoder().decode(RED));
        byte[] blue = AnimWebpWriter.extractFrameChunk(Base64.getDecoder().decode(BLUE));
        assertEquals("VP8 ", fourcc(red, 0));
        assertEquals("VP8 ", fourcc(blue, 0));
        assertEquals(red.length, 8 + le32(red, 4) + (le32(red, 4) & 1));

        File dir = Files.createTempDirectory("webp-test").toFile();
        File out = new File(dir, "anim.webp");
        AnimWebpWriter writer = new AnimWebpWriter(out, 32, 24);
        writer.addFrame(red, 83);
        writer.addFrame(blue, 100);
        writer.finish();
        assertEquals(2, writer.frameCount());

        byte[] data = Files.readAllBytes(out.toPath());
        assertEquals("RIFF", fourcc(data, 0));
        assertEquals(data.length - 8, le32(data, 4));
        assertEquals("WEBP", fourcc(data, 8));
        assertEquals("VP8X", fourcc(data, 12));
        assertEquals(10, le32(data, 16));
        assertEquals(0x02, data[20]); // animation flag, opaque frames only
        assertEquals(31, le24(data, 24));
        assertEquals(23, le24(data, 27));
        assertEquals("ANIM", fourcc(data, 30));
        assertEquals(6, le32(data, 34));
        assertEquals(0, le16(data, 42)); // loop forever

        int pos = 44;
        assertEquals("ANMF", fourcc(data, pos));
        assertEquals(16 + red.length, le32(data, pos + 4));
        int payload = pos + 8;
        assertEquals(0, le24(data, payload));
        assertEquals(0, le24(data, payload + 3));
        assertEquals(31, le24(data, payload + 6));
        assertEquals(23, le24(data, payload + 9));
        assertEquals(83, le24(data, payload + 12));
        assertEquals(0x02, data[payload + 15]); // no blend, no dispose
        assertArrayEquals(red, Arrays.copyOfRange(data, payload + 16, payload + 16 + red.length));
        pos += 8 + le32(data, pos + 4);

        assertEquals("ANMF", fourcc(data, pos));
        payload = pos + 8;
        assertEquals(100, le24(data, payload + 12));
        assertEquals(0x02, data[payload + 15]);
        assertArrayEquals(blue, Arrays.copyOfRange(data, payload + 16, payload + 16 + blue.length));
        pos += 8 + le32(data, pos + 4);
        assertEquals("no trailing bytes", data.length, pos);
        // Temp file cleanup.
        //noinspection ResultOfMethodCallIgnored
        out.delete();
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }

    @Test public void extractsBitstreamChunkSkippingOtherChunksAndPadsOddPayloads() throws Exception {
        byte[] payload = new byte[]{1, 2, 3, 4, 5, 6, 7}; // odd length -> 1 padding byte
        java.io.ByteArrayOutputStream riff = new java.io.ByteArrayOutputStream();
        riff.write("RIFF".getBytes(StandardCharsets.US_ASCII));
        riff.write(new byte[]{0, 0, 0, 0});
        riff.write("WEBP".getBytes(StandardCharsets.US_ASCII));
        riff.write("VP8X".getBytes(StandardCharsets.US_ASCII));
        riff.write(new byte[]{10, 0, 0, 0, 0x02, 0, 0, 0, 31, 0, 0, 23, 0, 0});
        riff.write("ICCP".getBytes(StandardCharsets.US_ASCII));
        riff.write(new byte[]{2, 0, 0, 0, 9, 9});
        riff.write("VP8 ".getBytes(StandardCharsets.US_ASCII));
        riff.write(new byte[]{7, 0, 0, 0});
        riff.write(payload);
        riff.write(0);
        byte[] chunk = AnimWebpWriter.extractFrameChunk(riff.toByteArray());
        assertEquals(16, chunk.length);
        assertEquals("VP8 ", fourcc(chunk, 0));
        assertEquals(7, le32(chunk, 4));
        for (int i = 0; i < 7; i++) assertEquals(payload[i], chunk[8 + i]);
        assertEquals(0, chunk[15]);

        // VP8L bitstreams are accepted too.
        java.io.ByteArrayOutputStream lossless = new java.io.ByteArrayOutputStream();
        lossless.write("RIFF".getBytes(StandardCharsets.US_ASCII));
        lossless.write(new byte[]{0, 0, 0, 0});
        lossless.write("WEBP".getBytes(StandardCharsets.US_ASCII));
        lossless.write("VP8L".getBytes(StandardCharsets.US_ASCII));
        lossless.write(new byte[]{2, 0, 0, 0, 42, 43, 0, 0});
        byte[] l = AnimWebpWriter.extractFrameChunk(lossless.toByteArray());
        assertEquals("VP8L", fourcc(l, 0));
    }
}
