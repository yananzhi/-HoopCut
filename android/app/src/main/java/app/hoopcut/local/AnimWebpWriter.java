package app.hoopcut.local;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;

/**
 * Minimal animated WebP muxer. Android has no animated-WebP encoder API, so each frame is
 * compressed separately with Bitmap.compress (single-frame VP8/VP8L WebP) and wrapped here in
 * VP8X / ANIM / ANMF chunks with full-canvas, no-blend frames and constant per-frame duration.
 */
final class AnimWebpWriter implements Closeable {
    private final int width, height;
    private final RandomAccessFile out;
    private int frames;
    private boolean finished;

    AnimWebpWriter(File file, int width, int height) throws IOException {
        if (width < 1 || height < 1 || width > 16_777_216 || height > 16_777_216) {
            throw new IOException("动图尺寸无效");
        }
        this.width = width;
        this.height = height;
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建临时目录");
        out = new RandomAccessFile(file, "rw");
        out.setLength(0);
        out.write(new byte[]{'R', 'I', 'F', 'F'});
        writeLE32(0); // total RIFF size, patched in finish()
        out.write(new byte[]{'W', 'E', 'B', 'P'});
        // VP8X: flags = animation only (no alpha / ICC / EXIF / XMP), then 24-bit canvas-1.
        out.write(new byte[]{'V', 'P', '8', 'X'});
        writeLE32(10);
        out.write(0x02);
        out.write(0);
        out.write(0);
        out.write(0);
        writeLE24(width - 1);
        writeLE24(height - 1);
        // ANIM: background colour (BGRA) and loop count (0 = loop forever).
        out.write(new byte[]{'A', 'N', 'I', 'M'});
        writeLE32(6);
        writeLE32(0);
        writeLE16(0);
    }

    int frameCount() {
        return frames;
    }

    /** @param frameChunk complete VP8 / VP8L chunk (fourcc + size + payload, padded to even). */
    void addFrame(byte[] frameChunk, int durationMs) throws IOException {
        if (finished) throw new IOException("动图写入器已关闭");
        int duration = Math.max(1, Math.min(0xFFFFFF, durationMs));
        int padded = frameChunk.length + (frameChunk.length & 1);
        long chunkSize = 16L + padded;
        out.write(new byte[]{'A', 'N', 'M', 'F'});
        writeLE32((int) chunkSize);
        writeLE24(0); // frame X / 2
        writeLE24(0); // frame Y / 2
        writeLE24(width - 1);
        writeLE24(height - 1);
        writeLE24(duration);
        out.write(0x02); // blending: do not blend; disposal: none
        out.write(frameChunk);
        if ((frameChunk.length & 1) != 0) out.write(0);
        frames++;
    }

    void finish() throws IOException {
        if (finished) return;
        finished = true;
        long length = out.length();
        out.seek(4);
        writeLE32((int) (length - 8));
        out.close();
    }

    @Override public void close() throws IOException {
        if (!finished) {
            finished = true;
            out.close();
        }
    }

    private void writeLE16(int value) throws IOException {
        out.write(value & 255);
        out.write((value >>> 8) & 255);
    }

    private void writeLE24(int value) throws IOException {
        out.write(value & 255);
        out.write((value >>> 8) & 255);
        out.write((value >>> 16) & 255);
    }

    private void writeLE32(int value) throws IOException {
        out.write(value & 255);
        out.write((value >>> 8) & 255);
        out.write((value >>> 16) & 255);
        out.write((value >>> 24) & 255);
    }

    /**
     * Extracts the VP8 / VP8L bitstream chunk (fourcc + size + payload + padding) from the
     * single-frame WebP produced by Bitmap.compress. Other chunks (ICCP, EXIF, XMP) are dropped.
     */
    static byte[] extractFrameChunk(byte[] webp) throws IOException {
        if (webp == null || webp.length < 20
                || webp[0] != 'R' || webp[1] != 'I' || webp[2] != 'F' || webp[3] != 'F'
                || webp[8] != 'W' || webp[9] != 'E' || webp[10] != 'B' || webp[11] != 'P') {
            throw new IOException("不是有效的 WebP 帧");
        }
        int pos = 12;
        while (pos + 8 <= webp.length) {
            int size = (webp[pos + 4] & 255) | ((webp[pos + 5] & 255) << 8)
                    | ((webp[pos + 6] & 255) << 16) | ((webp[pos + 7] & 255) << 24);
            if (size < 0 || pos + 8L + size > webp.length) break;
            boolean bitstream = webp[pos] == 'V' && webp[pos + 1] == 'P' && webp[pos + 2] == '8'
                    && (webp[pos + 3] == ' ' || webp[pos + 3] == 'L');
            if (bitstream) {
                int padded = size + (size & 1);
                byte[] chunk = new byte[8 + padded];
                System.arraycopy(webp, pos, chunk, 0, 8 + size);
                return chunk;
            }
            pos += 8 + size + (size & 1);
        }
        throw new IOException("WebP 帧缺少 VP8 数据");
    }
}
