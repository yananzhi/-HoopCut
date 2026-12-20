package app.hoopcut.local;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Pure-JVM tests for the Apple Live Photo JPEG/MOV container writer. */
public class LivePhotoPackagerTest {
    private static final String ID = "12345678-1234-4234-8234-123456789abc";
    private static final String JPEG_B64 =
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBQYFBAYGBQYHBwYIChAKCgkJChQODwwQFxQYGBcUFhYaHSUfGhsjHBYWICwgIyYnKSopGR8tMC0oMCUoKSj/2wBDAQcHBwoIChMKChMoGhYaKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCj/wAARCAAkAEADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDnqKKK/RT4QKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigD/9k=";

    private static byte[] tinyJpeg() {
        return Base64.getDecoder().decode(JPEG_B64);
    }

    @Test public void jpegGetsPaddedAppleMakerNoteAndKeepsImageData() throws Exception {
        byte[] original = tinyJpeg();

        byte[] result = LivePhotoPackager.addLivePhotoExif(original, ID, new Date(0));
        assertArrayEquals(new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe1},
                java.util.Arrays.copyOf(result, 4));
        String latin = new String(result, StandardCharsets.ISO_8859_1);
        assertTrue(latin.contains("Apple iOS"));
        assertTrue("canonical uppercase UUID", latin.contains(ID.toUpperCase(Locale.US)));
        assertTrue("standard EXIF version", latin.contains("0232"));
        byte[] note = "Apple iOS".getBytes(StandardCharsets.ISO_8859_1);
        int pos = indexOf(result, note);
        assertTrue(pos >= 0);
        // Tag 0x0011 entry follows MakerNoteVersion: verify its value is the UUID ASCII string.
        int uuidPos = indexOf(result, ID.toUpperCase(Locale.US).getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(uuidPos > pos);
        // The APP1 EXIF segment must stay within the JPEG 16-bit length limit, and the image
        // payload must still terminate with the JPEG EOI marker.
        int app1Length = ((result[4] & 0xff) << 8) | (result[5] & 0xff);
        assertTrue(app1Length > 1568 && pos < app1Length);
        assertEquals((byte) 0xff, result[result.length - 2]);
        assertEquals((byte) 0xd9, result[result.length - 1]);
    }

    @Test public void movieWriterRelocatesVideoAndAudioTracksAndAddsLivePhotoMetadata() throws Exception {
        byte[] videoSample = "VIDEO-H264-SAMPLE".getBytes(StandardCharsets.ISO_8859_1);
        byte[] audioSample = "AAC-AUDIO-SAMPLE".getBytes(StandardCharsets.ISO_8859_1);
        byte[] source = buildSourceMp4(videoSample, audioSample);

        byte[] output = LivePhotoPackager.buildLivePhotoMovie(source, ID, 0.75, new Date(0));
        String latin = new String(output, StandardCharsets.ISO_8859_1);
        assertTrue("QuickTime ftyp brand", latin.startsWith("\0\0\0\u0014ftypqt  "));
        assertTrue(latin.contains("com.apple.quicktime.content.identifier"));
        assertTrue(latin.contains(ID.toUpperCase(Locale.US)));
        assertTrue(latin.contains("com.apple.quicktime.still-image-time"));
        assertTrue(latin.contains("mebx"));
        assertTrue(latin.contains("Apple") == false); // EXIF is not part of the movie

        // Parse patched stco entries from the rebuilt moov; they must point at the original
        // video/audio samples in the relocated mdat and at the 9-byte still-image-time sample.
        int moov = indexOf(output, "moov".getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(moov >= 4);
        List<Long> offsets = new ArrayList<>();
        int pos = 0;
        while (true) {
            pos = indexOf(output, "stco".getBytes(StandardCharsets.ISO_8859_1), pos);
            if (pos < 0) break;
            int payload = pos + 4;
            long count = u32(output, payload + 4);
            assertEquals(1, count);
            offsets.add(u32(output, payload + 8));
            pos = payload + 8;
        }
        assertEquals("video + audio + timed metadata stco entries", 3, offsets.size());
        assertBytes(output, offsets.get(0), videoSample);
        assertBytes(output, offsets.get(1), audioSample);
        assertBytes(output, offsets.get(2), new byte[]{0, 0, 0, 9, 0, 0, 0, 1, (byte) 0xff});
    }

    @Test public void movieWriterRejectsUnsupportedCodec() throws Exception {
        byte[] videoSample = "x".getBytes(StandardCharsets.ISO_8859_1);
        byte[] source = buildSourceMp4(videoSample, "a".getBytes(StandardCharsets.ISO_8859_1), "vp09");
        try {
            LivePhotoPackager.buildLivePhotoMovie(source, ID, 0.5, new Date(0));
            fail("expected unsupported codec failure");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("vp09"));
        }
    }

    // ------------------------------------------------------------------ fixture helpers

    private static byte[] buildSourceMp4(byte[] videoSample, byte[] audioSample) throws IOException {
        return buildSourceMp4(videoSample, audioSample, "avc1");
    }

    private static byte[] buildSourceMp4(byte[] videoSample, byte[] audioSample, String codec)
            throws IOException {
        byte[] ftyp = box("ftyp", concat(ascii("isom"), u32(512), ascii("isomavc1")));
        byte[] mvhd = fullBox("mvhd", 0, 0, concat(
                u32(0), u32(0), u32(1000), u32(1500), u32(0x10000), u16(0x100), new byte[10],
                new byte[36], new byte[24], u32(3)));
        // First pass with placeholder offsets to find the moov size, then rebuild with real offsets.
        byte[] probe = concat(ftyp, buildMoov(mvhd, codec, 0, 0));
        long mdatPayloadStart = probe.length + 8L;
        byte[] moov = buildMoov(mvhd, codec, mdatPayloadStart, mdatPayloadStart + videoSample.length);
        byte[] mdat = box("mdat", concat(videoSample, audioSample));
        return concat(ftyp, moov, mdat);
    }

    private static byte[] buildMoov(byte[] mvhd, String codec, long videoOffset, long audioOffset) {
        byte[] stsd = fullBox("stsd", 0, 0, concat(u32(1), box(codec, new byte[8])));
        byte[] videoStbl = box("stbl", concat(stsd, fullBox("stco", 0, 0, concat(u32(1), u32(videoOffset)))));
        byte[] video = box("trak", concat(
                fullBox("tkhd", 0, 0, concat(u32(0), u32(0), u32(1), u32(0), u32(1500), new byte[60])),
                box("mdia", concat(
                        box("hdlr", concat(new byte[8], ascii("vide"), new byte[13])),
                        box("minf", videoStbl)))));
        byte[] audioStbl = box("stbl", fullBox("stco", 0, 0, concat(u32(1), u32(audioOffset))));
        byte[] audio = box("trak", concat(
                fullBox("tkhd", 0, 0, concat(u32(0), u32(0), u32(2), u32(0), u32(1500), new byte[60])),
                box("mdia", concat(
                        box("hdlr", concat(new byte[8], ascii("soun"), new byte[13])),
                        box("minf", audioStbl)))));
        return box("moov", concat(mvhd, video, audio));
    }

    private static void assertBytes(byte[] data, long offset, byte[] expected) {
        for (int i = 0; i < expected.length; i++) {
            assertEquals("byte at " + (offset + i), expected[i], data[(int) offset + i]);
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        return indexOf(haystack, needle, 0);
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static long u32(byte[] data, int offset) {
        return ((long) (data[offset] & 0xff) << 24) | ((long) (data[offset + 1] & 0xff) << 16)
                | ((long) (data[offset + 2] & 0xff) << 8) | (data[offset + 3] & 0xffL);
    }

    private static byte[] box(String type, byte[] payload) {
        return concat(u32(8L + payload.length), ascii(type), payload);
    }

    private static byte[] fullBox(String type, int version, int flags, byte[] payload) {
        return box(type, concat(u32(((long) version << 24) | flags), payload));
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] u16(int value) {
        return new byte[]{(byte) (value >>> 8), (byte) value};
    }

    private static byte[] u32(long value) {
        return new byte[]{(byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value};
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) length += part.length;
        byte[] out = new byte[length];
        int pos = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, pos, part.length);
            pos += part.length;
        }
        return out;
    }
}
