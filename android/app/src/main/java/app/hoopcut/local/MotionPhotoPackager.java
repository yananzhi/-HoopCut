package app.hoopcut.local;

import androidx.annotation.OptIn;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.muxer.MuxerUtil;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;

/**
 * Wraps Media3's official Motion Photo 1.0 builder (available since Media3 1.9.0).
 * The JPEG stays untouched except for an inserted XMP APP1 segment; the H.264/AAC MP4 is
 * appended byte-for-byte, so its audio track is preserved.
 */
@OptIn(markerClass = UnstableApi.class)
final class MotionPhotoPackager {
    private MotionPhotoPackager() {}

    static void pack(File jpeg, File mp4, File output, long imagePresentationTimestampUs)
            throws IOException {
        if (imagePresentationTimestampUs < -1) throw new IOException("封面时间戳无效");
        File parent = output.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("无法创建临时目录");
        }
        try (FileInputStream image = new FileInputStream(jpeg);
             FileInputStream video = new FileInputStream(mp4);
             FileOutputStream out = new FileOutputStream(output);
             FileChannel channel = out.getChannel()) {
            MuxerUtil.createMotionPhotoFromJpegImageAndBmffVideo(
                    image, imagePresentationTimestampUs, video, MimeTypes.VIDEO_MP4, channel);
            channel.force(false);
        } catch (IOException | RuntimeException e) {
            //noinspection ResultOfMethodCallIgnored
            output.delete();
            throw e;
        }
    }
}
