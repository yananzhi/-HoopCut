package app.hoopcut.local;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/** Importing the user's own audio, reading its duration and decoding waveform peaks locally. */
final class AudioStore {
    private AudioStore() {}

    static String queryName(Context context, Uri uri) {
        String name = null;
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0 && !cursor.isNull(idx)) name = cursor.getString(idx);
            }
        } catch (Exception ignored) {}
        if (name == null || name.trim().isEmpty()) name = "配音.mp3";
        return name;
    }

    static String extensionOf(Context context, String name, Uri uri) {
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            String ext = name.substring(dot + 1).toLowerCase(Locale.US);
            if (ext.matches("[a-z0-9]{1,5}")) return ext;
        }
        try {
            String mime = context.getContentResolver().getType(uri);
            if (mime != null) {
                String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
                if (ext != null && ext.matches("[a-z0-9]{1,5}")) return ext;
            }
        } catch (Exception ignored) {}
        return "mp3";
    }

    /** Copies a picked audio document into private storage so later exports never need URI grants. */
    static File copyToPrivate(Context context, Uri uri, String displayName) throws IOException {
        String ext = extensionOf(context, displayName, uri);
        File dir = new File(context.getFilesDir(), "audio");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建音频缓存目录");
        String hash = DraftStore.sha256(uri + ":" + displayName).substring(0, 24);
        File dest = new File(dir, hash + "." + ext);
        if (dest.isFile() && dest.length() > 0) return dest;
        File part = new File(dir, dest.getName() + ".part");
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IOException("无法打开所选音频");
            try (FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[128 * 1024];
                for (int n; (n = in.read(buffer)) != -1; ) out.write(buffer, 0, n);
                out.flush();
            }
        }
        try {
            Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            if (!part.renameTo(dest)) {
                part.delete();
                throw e;
            }
        }
        return dest;
    }

    static double durationSeconds(String path) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(path);
            String value = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (value == null) return 0.0;
            return Long.parseLong(value) / 1000.0;
        } catch (Exception e) {
            return 0.0;
        } finally {
            try { retriever.release(); } catch (Exception ignored) {}
        }
    }

    /** Decode a mono waveform preview (MediaCodec); falls back to deterministic bars on failure. */
    static float[] peaks(String path, int bars) {
        try {
            float[] p = decodePeaks(path, bars);
            if (p != null) return p;
        } catch (Throwable ignored) {}
        return fallbackPeaks(path, bars);
    }

    private static float[] decodePeaks(String path, int bars) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try {
            extractor.setDataSource(path);
            int track = -1;
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    format = f;
                    break;
                }
            }
            if (track < 0 || format == null) return null;
            extractor.selectTrack(track);
            long durationUs = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 0L;
            int sampleRate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            String mime = format.getString(MediaFormat.KEY_MIME);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();
            float[] out = new float[bars];
            float[] all = durationUs > 0 ? null : new float[4096];
            int allCount = 0;
            long totalSamples = durationUs > 0 ? Math.max(1L, durationUs * sampleRate / 1_000_000L) : 0L;
            long sampleCursor = 0L;
            boolean inputDone = false, outputDone = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            int encoding = AudioFormat.ENCODING_PCM_16BIT;
            int loops = 0;
            while (!outputDone && loops++ < 200000) {
                if (!inputDone) {
                    int inIndex = codec.dequeueInputBuffer(10_000);
                    if (inIndex >= 0) {
                        ByteBuffer inBuf = codec.getInputBuffer(inIndex);
                        int size = inBuf == null ? -1 : extractor.readSampleData(inBuf, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int outIndex = codec.dequeueOutputBuffer(info, 10_000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_PCM_ENCODING)) encoding = of.getInteger(MediaFormat.KEY_PCM_ENCODING);
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    totalSamples = durationUs > 0 ? Math.max(1L, durationUs * sampleRate / 1_000_000L) : 0L;
                } else if (outIndex >= 0) {
                    ByteBuffer buf = codec.getOutputBuffer(outIndex);
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset);
                        buf.limit(info.offset + info.size);
                        buf.order(ByteOrder.nativeOrder());
                        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                            FloatBuffer fb = buf.asFloatBuffer();
                            while (fb.hasRemaining()) {
                                float v = Math.abs(fb.get());
                                if (totalSamples > 0) {
                                    int b = (int) Math.min(bars - 1, sampleCursor * bars / totalSamples);
                                    if (v > out[b]) out[b] = v;
                                } else if (all != null && allCount < all.length) all[allCount++] = v;
                                sampleCursor++;
                            }
                        } else if (encoding == AudioFormat.ENCODING_PCM_8BIT) {
                            while (buf.hasRemaining()) {
                                float v = Math.abs(((buf.get() & 0xff) - 128) / 128f);
                                if (totalSamples > 0) {
                                    int b = (int) Math.min(bars - 1, sampleCursor * bars / totalSamples);
                                    if (v > out[b]) out[b] = v;
                                } else if (all != null && allCount < all.length) all[allCount++] = v;
                                sampleCursor++;
                            }
                        } else {
                            ShortBuffer sb = buf.asShortBuffer();
                            while (sb.hasRemaining()) {
                                float v = Math.abs(sb.get() / 32768f);
                                if (totalSamples > 0) {
                                    int b = (int) Math.min(bars - 1, sampleCursor * bars / totalSamples);
                                    if (v > out[b]) out[b] = v;
                                } else if (all != null && allCount < all.length) all[allCount++] = v;
                                sampleCursor++;
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                }
            }
            if (totalSamples <= 0 && all != null && allCount > 0) {
                long total = allCount;
                for (int i = 0; i < allCount; i++) {
                    int b = (int) Math.min(bars - 1, i * (long) bars / total);
                    if (all[i] > out[b]) out[b] = all[i];
                }
            }
            float top = 0f;
            for (float v : out) top = Math.max(top, v);
            if (top < 1e-5f) return null;
            for (int i = 0; i < bars; i++) out[i] = (float) Math.min(1.0, Math.pow(out[i] / top, 0.72));
            return out;
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                try { codec.release(); } catch (Exception ignored) {}
            }
            try { extractor.release(); } catch (Exception ignored) {}
        }
    }

    private static float[] fallbackPeaks(String path, int bars) {
        float[] out = new float[bars];
        try (FileInputStream in = new FileInputStream(path)) {
            byte[] sample = new byte[4096];
            int n = in.read(sample);
            long seed = 1469598103934665603L;
            if (n > 0) for (int i = 0; i < n; i++) seed = (seed ^ (sample[i] & 0xff)) * 1099511628211L;
            java.util.Random random = new java.util.Random(seed);
            for (int i = 0; i < bars; i++) {
                double wave = 0.55 + 0.3 * Math.sin(i * 0.37) + 0.1 * Math.sin(i * 0.11 + 1.3);
                out[i] = (float) Math.max(0.12, Math.min(0.95, wave + random.nextDouble() * 0.18));
            }
        } catch (Exception e) {
            java.util.Arrays.fill(out, 0.4f);
        }
        return out;
    }
}
