package app.hoopcut.local;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;

/** Verifies Motion Photo 1.0 packaging through Media3's official MuxerUtil. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MotionPhotoPackagerTest {
    private static final String JPEG_B64 =
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBQYFBAYGBQYHBwYIChAKCgkJChQODwwQFxQYGBcUFhYaHSUfGhsjHBYWICwgIyYnKSopGR8tMC0oMCUoKSj/2wBDAQcHBwoIChMKChMoGhYaKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCj/wAARCAAkAEADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDnqKKK/RT4QKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigAooooAKKKKACiiigD/9k=";

    private static byte[] jpeg() {
        return Base64.getDecoder().decode(JPEG_B64);
    }

    private static byte[] fakeMp4() {
        byte[] payload = "fake-h264-aac-video-payload".getBytes(StandardCharsets.ISO_8859_1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // ftyp box (24 bytes) + mdat box holding dummy bytes; MuxerUtil appends this unchanged.
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(24);
        out.writeBytes("ftypisom".getBytes(StandardCharsets.ISO_8859_1));
        out.writeBytes(new byte[]{0, 0, 2, 0});
        out.writeBytes("isommp42".getBytes(StandardCharsets.ISO_8859_1));
        int mdatSize = 8 + payload.length;
        out.write(mdatSize >>> 24);
        out.write(mdatSize >>> 16);
        out.write(mdatSize >>> 8);
        out.write(mdatSize);
        out.writeBytes("mdat".getBytes(StandardCharsets.ISO_8859_1));
        out.writeBytes(payload);
        return out.toByteArray();
    }

    @Test public void motionPhotoContainsMotionPhoto10XmpAndExactAppendedMp4() throws Exception {
        File dir = Files.createTempDirectory("hoopcut-motion-test").toFile();
        File jpegFile = new File(dir, "still.jpg");
        File mp4File = new File(dir, "clip.mp4");
        File output = new File(dir, "outMP.jpg");
        byte[] jpeg = jpeg();
        byte[] mp4 = fakeMp4();
        Files.write(jpegFile.toPath(), jpeg);
        Files.write(mp4File.toPath(), mp4);

        MotionPhotoPackager.pack(jpegFile, mp4File, output, 1_250_000L);

        byte[] result = Files.readAllBytes(output.toPath());
        assertArrayEquals(new byte[]{(byte) 0xff, (byte) 0xd8}, java.util.Arrays.copyOf(result, 2));
        String latin = new String(result, StandardCharsets.ISO_8859_1);
        assertTrue(latin.contains("http://ns.adobe.com/xap/1.0/\0"));
        assertTrue(latin.contains("GCamera:MotionPhoto=\"1\""));
        assertTrue(latin.contains("GCamera:MotionPhotoVersion=\"1\""));
        assertTrue(latin.contains("GCamera:MotionPhotoPresentationTimestampUs=\"1250000\""));
        assertTrue(latin.contains("Item:Semantic=\"Primary\""));
        assertTrue(latin.contains("Item:Semantic=\"MotionPhoto\""));
        assertTrue(latin.contains("Item:Length=\"" + mp4.length + "\""));
        assertTrue(latin.contains("Item:Mime=\"video/mp4\""));
        assertArrayEquals("MP4 video (and its AAC audio) is appended byte-for-byte",
                mp4, java.util.Arrays.copyOfRange(result, result.length - mp4.length, result.length));
        assertTrue("JPEG EOI marker remains intact", latin.substring(0, latin.length() - mp4.length).contains("\u00ff\u00d9"));

        // Output must clean up on invalid timestamp without leaving a partial file.
        File bad = new File(dir, "badMP.jpg");
        try {
            MotionPhotoPackager.pack(jpegFile, mp4File, bad, -2L);
            org.junit.Assert.fail("expected invalid timestamp rejection");
        } catch (java.io.IOException expected) {
            assertTrue(!bad.exists());
        }
        // Keep temp dir clean.
        //noinspection ResultOfMethodCallIgnored
        jpegFile.delete();
        //noinspection ResultOfMethodCallIgnored
        mp4File.delete();
        //noinspection ResultOfMethodCallIgnored
        output.delete();
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }
}
