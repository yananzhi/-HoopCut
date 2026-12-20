package app.hoopcut.local;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;

/**
 * Exports silent animated WebP highlights (480 px wide, 12 fps, ~75 quality). Android has no
 * animated-WebP encoder, so frames are decoded with MediaCodec, converted straight to scaled
 * ARGB bitmaps, compressed to single-frame VP8 WebP and muxed by AnimWebpWriter. Combined files
 * with several goals fade out to black at each clip end and fade in on the next clip.
 */
final class WebpExporter {
    private static final String TAG = "HoopCut";
    private static final String ALBUM = "篮刻";
    private static final String PICTURES = Environment.DIRECTORY_PICTURES + "/" + ALBUM;
    private static final int MAX_WIDTH = 480, FPS = 12, QUALITY = 75, FADE_MS = 300;
    private static final double INTERVAL_MS = 1000.0 / FPS;

    interface Listener {
        void onProgress(int percent, String message);

        void onSuccess(List<Uri> outputs, String description, int count);

        void onError(String message);

        void onCancelled();
    }

    private static final class Cancelled extends Exception {}
    private static final class PublishResult {
        final List<Uri> uris;
        final String description;
        PublishResult(List<Uri> uris, String description) { this.uris = uris; this.description = description; }
    }

    private final Context context;
    private final File source;
    private final VideoScan.Video video;
    private final String stem;
    private final List<long[]> clips = new ArrayList<>();
    private final boolean separate;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final File workDir;
    private final List<File> outputs = new ArrayList<>();
    private volatile boolean cancelRequested;
    private volatile boolean terminal;
    private Thread thread;
    private int lastPercent = -1;
    private long lastProgressAt;

    WebpExporter(Context context, File source, VideoScan.Video video, String stem,
                 List<double[]> rangesSec, boolean separate, Listener listener) {
        this.context = context.getApplicationContext();
        this.source = source;
        this.video = video;
        this.stem = Exporter.cleanName(stem);
        this.separate = separate;
        this.listener = listener;
        for (double[] range : rangesSec) {
            long start = Math.max(0, Math.round(range[0] * 1000));
            long end = Math.min(video.durationMs(), Math.round(range[1] * 1000));
            if (end > start) clips.add(new long[]{start, end});
        }
        clips.sort(Comparator.comparingLong(a -> a[0]));
        this.workDir = new File(this.context.getCacheDir(), "webp-" + System.nanoTime());
    }

    void start() {
        if (clips.isEmpty()) {
            finishError("请至少选择一个有效片段。");
            return;
        }
        if (!workDir.isDirectory() && !workDir.mkdirs()) {
            finishError("无法创建临时目录，请检查存储空间。");
            return;
        }
        thread = new Thread(this::run, "hoopcut-webp");
        thread.start();
    }

    void cancel() {
        cancelRequested = true;
        Thread running = thread;
        if (running != null) running.interrupt();
    }

    private boolean cancelled() {
        return cancelRequested || Thread.currentThread().isInterrupted();
    }

    private void run() {
        try {
            if (cancelled()) throw new Cancelled();
            int dw = Math.max(1, video.displayWidth()), dh = Math.max(1, video.displayHeight());
            float scale = Math.min(1f, MAX_WIDTH / (float) dw);
            int outW = Math.max(2, Math.round(dw * scale));
            int outH = Math.max(2, Math.round(dh * scale));
            prepareOutputs();
            try {
                encode(false, outW, outH);
            } catch (VideoScan.DecoderFailure first) {
                if (cancelled()) throw new Cancelled();
                Log.w(TAG, "webp decode failed, retrying with software decoder", first);
                prepareOutputs();
                encode(true, outW, outH);
            }
            if (cancelled()) throw new Cancelled();
            progress(95, separate ? "正在保存动图到相册" : "正在保存到相册");
            final PublishResult result = publish();
            main.post(() -> {
                if (terminal) return;
                if (cancelled()) { finishCancelled(); return; }
                terminal = true;
                cleanupLater();
                listener.onProgress(100, "动图已导出");
                listener.onSuccess(result.uris, result.description, result.uris.size());
            });
        } catch (Cancelled | CancellationException e) {
            main.post(this::finishCancelled);
        } catch (VideoScan.DecoderFailure e) {
            main.post(() -> finishError("手机无法读取这个视频的画面，请试试 H.264 MP4。"));
        } catch (Throwable e) {
            Log.w(TAG, "webp export failed", e);
            String message = e.getMessage();
            if (message == null || message.isEmpty()) message = e.getClass().getSimpleName();
            final String text = message.length() > 560 ? message.substring(0, 560) : message;
            main.post(() -> finishError("动图导出失败：" + text));
        }
    }

    private void prepareOutputs() {
        outputs.clear();
        if (separate) {
            for (int i = 0; i < clips.size(); i++) {
                outputs.add(new File(workDir, String.format(Locale.US, "clip-%03d.webp", i + 1)));
            }
        } else {
            outputs.add(new File(workDir, "animation.webp"));
        }
        for (File file : outputs) {
            if (file.exists()) file.delete();
        }
    }

    private void encode(boolean software, int outW, int outH) throws Exception {
        final int n = clips.size();
        final AnimWebpWriter[] writers = new AnimWebpWriter[n];
        final AnimWebpWriter[] all = new AnimWebpWriter[separate ? n : 1];
        final int[] frameCounts = new int[n];
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        boolean started = false;
        try {
            if (separate) {
                for (int i = 0; i < n; i++) {
                    writers[i] = new AnimWebpWriter(outputs.get(i), outW, outH);
                    all[i] = writers[i];
                }
            } else {
                AnimWebpWriter writer = new AnimWebpWriter(outputs.get(0), outW, outH);
                all[0] = writer;
            }
            try {
                extractor.setDataSource(source.getAbsolutePath());
            } catch (IOException e) {
                throw new IOException("无法打开这个视频，请重新选择。", e);
            }
            MediaFormat format = VideoScan.selectVideo(extractor);
            String mime = format.getString(MediaFormat.KEY_MIME);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            format.setInteger(MediaFormat.KEY_ROTATION, 0);
            decoder = software ? VideoScan.softwareDecoder(mime, format) : MediaCodec.createDecoderByType(mime);
            decoder.configure(format, null, null, 0);
            decoder.start();
            started = true;

            MediaCodec.BufferInfo sample = new MediaCodec.BufferInfo();
            MediaFormat colorFormat = format;
            FrameBitmap frameBitmap = new FrameBitmap(outW, outH);
            ByteArrayOutputStream encoded = new ByteArrayOutputStream(64 * 1024);
            double[] nextSample = new double[n];
            for (int i = 0; i < n; i++) nextSample[i] = clips.get(i)[0];
            int[] matches = new int[n];
            int head = 0, doneCount = 0;
            boolean inputEnded = false, outputEnded = false, allDone = false;
            long origin = -1, lastActivity = System.nanoTime();
            lastProgressAt = 0;
            int lastPercentLocal = -1;

            while (!outputEnded && !allDone) {
                if (cancelled()) throw new Cancelled();
                if (!inputEnded) {
                    int inIndex = decoder.dequeueInputBuffer(2_000);
                    if (inIndex >= 0) {
                        ByteBuffer input = decoder.getInputBuffer(inIndex);
                        if (input == null) throw new VideoScan.DecoderFailure(null);
                        input.clear();
                        int size = extractor.readSampleData(input, 0);
                        if (size < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEnded = true;
                        } else {
                            long pts = extractor.getSampleTime();
                            if (origin < 0) origin = Math.max(0, pts);
                            decoder.queueInputBuffer(inIndex, 0, size, pts, 0);
                            extractor.advance();
                        }
                        lastActivity = System.nanoTime();
                    }
                }
                int outIndex = decoder.dequeueOutputBuffer(sample, 5_000);
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    colorFormat = decoder.getOutputFormat();
                    lastActivity = System.nanoTime();
                } else if (outIndex >= 0) {
                    outputEnded = (sample.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    double tMs = Math.max(0, sample.presentationTimeUs - Math.max(0, origin)) / 1000.0;
                    try {
                        if (sample.size > 0) {
                            while (head < n && tMs > clips.get(head)[1] + 0.001) head++;
                            int count = 0;
                            for (int i = head; i < n; i++) {
                                long[] clip = clips.get(i);
                                if (clip[0] > tMs + 0.001) break;
                                if (tMs <= clip[1] + 0.001 && tMs + 0.001 >= nextSample[i]) matches[count++] = i;
                            }
                            if (count > 0) {
                                int primary = matches[0];
                                int brightness = 256;
                                if (!separate && n > 1) {
                                    long[] clip = clips.get(primary);
                                    double factor = 1.0;
                                    if (primary > 0) factor = Math.min(factor, Math.max(0, (tMs - clip[0]) / FADE_MS));
                                    if (primary < n - 1) factor = Math.min(factor, Math.max(0, (clip[1] - tMs) / FADE_MS));
                                    brightness = (int) Math.round(Math.max(0, Math.min(1, factor)) * 256);
                                }
                                Bitmap bitmap;
                                try (Image image = decoder.getOutputImage(outIndex)) {
                                    if (image == null || image.getPlanes() == null || image.getPlanes().length < 3) {
                                        throw new VideoScan.DecoderFailure(null);
                                    }
                                    try {
                                        bitmap = frameBitmap.render(image, video.rotation(), colorFormat, brightness);
                                    } catch (RuntimeException e) {
                                        throw new VideoScan.DecoderFailure(e);
                                    }
                                }
                                encoded.reset();
                                if (!bitmap.compress(compressFormat(), QUALITY, encoded)) throw new IOException("WebP 编码失败");
                                byte[] chunk = AnimWebpWriter.extractFrameChunk(encoded.toByteArray());
                                int frameDuration = (int) Math.round(INTERVAL_MS);
                                for (int m = 0; m < count; m++) {
                                    int i = matches[m];
                                    if (separate) writers[i].addFrame(chunk, frameDuration);
                                    else all[0].addFrame(chunk, frameDuration);
                                    frameCounts[i]++;
                                    nextSample[i] += INTERVAL_MS;
                                    if (nextSample[i] > clips.get(i)[1] + 0.001) doneCount++;
                                }
                                allDone = doneCount >= n;
                                long now = System.nanoTime();
                                if (now - lastProgressAt > 150_000_000L) {
                                    lastProgressAt = now;
                                    double fraction = 0;
                                    for (int i = 0; i < n; i++) {
                                        long[] clip = clips.get(i);
                                        double f = (nextSample[i] - clip[0]) / Math.max(1.0, clip[1] - clip[0]);
                                        fraction += Math.max(0, Math.min(1, f));
                                    }
                                    fraction /= n;
                                    int pct = (int) Math.max(1, Math.min(93, Math.round(1 + fraction * 92)));
                                    if (pct != lastPercentLocal) {
                                        lastPercentLocal = pct;
                                        String msg = separate
                                                ? "正在生成第 " + Math.min(n, primary + 1) + " / " + n + " 个动图"
                                                : "正在生成动图集锦";
                                        progress(pct, msg);
                                    }
                                }
                            }
                        }
                    } finally {
                        decoder.releaseOutputBuffer(outIndex, false);
                    }
                    lastActivity = System.nanoTime();
                }
                if (System.nanoTime() - lastActivity > 12_000_000_000L) throw new VideoScan.DecoderFailure(null);
            }
            if (cancelled()) throw new Cancelled();
            for (AnimWebpWriter writer : all) if (writer != null) writer.finish();
            for (int i = 0; i < n; i++) {
                if (frameCounts[i] == 0) throw new IOException("未能读取到足够的视频画面");
            }
        } catch (VideoScan.DecoderFailure e) {
            throw e;
        } catch (Cancelled | CancellationException e) {
            throw new Cancelled();
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new VideoScan.DecoderFailure(e);
        } finally {
            for (AnimWebpWriter writer : all) {
                if (writer != null) {
                    try { writer.close(); } catch (IOException ignored) {}
                }
            }
            if (decoder != null) {
                if (started) {
                    try { decoder.stop(); } catch (IllegalStateException ignored) {}
                }
                try { decoder.release(); } catch (RuntimeException ignored) {}
            }
            try { extractor.release(); } catch (RuntimeException ignored) {}
        }
    }

    @SuppressWarnings("deprecation")
    private static Bitmap.CompressFormat compressFormat() {
        return Build.VERSION.SDK_INT >= 30 ? Bitmap.CompressFormat.WEBP_LOSSY : Bitmap.CompressFormat.WEBP;
    }

    // ---- MediaStore publishing ----

    private PublishResult publish() throws Exception {
        ContentResolver resolver = context.getContentResolver();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String folder = stem + "-进球-" + stamp;
        String relative = separate ? PICTURES + "/" + folder : PICTURES;
        boolean nested = separate;
        List<Uri> uris = new ArrayList<>();
        String firstRel = null, firstDisplay = null;
        try {
            for (int i = 0; i < outputs.size(); i++) {
                if (cancelled()) throw new Cancelled();
                String name = separate ? String.format(Locale.US, "进球-%03d.webp", i + 1) : stem + "-集锦.webp";
                Uri uri = null;
                if (separate && !nested) {
                    name = folder + "-" + String.format(Locale.US, "%03d", i + 1) + ".webp";
                    uri = insertPending(resolver, PICTURES, name);
                } else {
                    try {
                        uri = insertPending(resolver, relative, name);
                    } catch (RuntimeException e) {
                        if (!separate) throw e;
                        Log.w(TAG, "nested relative path rejected, falling back to album root", e);
                    }
                    if (uri == null && separate) {
                        nested = false;
                        name = folder + "-" + String.format(Locale.US, "%03d", i + 1) + ".webp";
                        uri = insertPending(resolver, PICTURES, name);
                    }
                }
                if (uri == null) throw new IOException("无法在相册中创建动图文件");
                uris.add(uri);
                try {
                    copyToUri(outputs.get(i), resolver, uri);
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    resolver.update(uri, done, null, null);
                } catch (Exception e) {
                    try { resolver.delete(uri, null, null); } catch (Exception ignored) {}
                    uris.remove(uris.size() - 1);
                    throw e;
                }
                if (i == 0) {
                    String[] info = queryInfo(resolver, uri);
                    firstRel = info[0];
                    firstDisplay = info[1] != null ? info[1] : name;
                }
                progress(97, separate ? "正在保存动图 " + (i + 1) + " / " + outputs.size() : "正在保存到相册");
            }
        } catch (Exception e) {
            for (Uri uri : uris) {
                try { resolver.delete(uri, null, null); } catch (Exception ignored) {}
            }
            throw e;
        }
        String place = firstRel != null ? firstRel : relative;
        if (place.startsWith(Environment.DIRECTORY_PICTURES + "/")) {
            place = "图片/" + place.substring(Environment.DIRECTORY_PICTURES.length() + 1);
        }
        if (!place.endsWith("/")) place += "/";
        String description = separate
                ? place + "（共 " + outputs.size() + " 个动图）"
                : place + firstDisplay;
        return new PublishResult(uris, description);
    }

    private Uri insertPending(ContentResolver resolver, String relative, String name) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/webp");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relative.endsWith("/") ? relative : relative + "/");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        return resolver.insert(collection, values);
    }

    private void copyToUri(File file, ContentResolver resolver, Uri uri) throws Exception {
        try (InputStream in = new FileInputStream(file);
             OutputStream out = resolver.openOutputStream(uri, "w")) {
            if (out == null) throw new IOException("无法写入相册");
            byte[] buffer = new byte[128 * 1024];
            for (int n; (n = in.read(buffer)) != -1; ) {
                if (cancelled()) throw new Cancelled();
                out.write(buffer, 0, n);
            }
            out.flush();
        }
    }

    private static String[] queryInfo(ContentResolver resolver, Uri uri) {
        String[] result = new String[]{null, null};
        try (Cursor cursor = resolver.query(uri, new String[]{
                MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                result[0] = cursor.getString(0);
                result[1] = cursor.getString(1);
            }
        } catch (Exception ignored) {}
        return result;
    }

    // ---- progress / terminal callbacks ----

    private void progress(int percent, String message) {
        if (terminal) return;
        percent = Math.max(0, Math.min(99, percent));
        long now = System.nanoTime();
        if (percent == lastPercent && percent < 98 && now - lastProgressAt < 150_000_000L) return;
        lastPercent = percent;
        lastProgressAt = now;
        listener.onProgress(percent, message);
    }

    private void finishCancelled() {
        if (terminal) return;
        terminal = true;
        cleanupLater();
        listener.onCancelled();
    }

    private void finishError(String message) {
        if (terminal) return;
        terminal = true;
        cleanupLater();
        listener.onError(message.length() > 600 ? message.substring(0, 600) : message);
    }

    private void cleanupLater() {
        main.postDelayed(() -> deleteTree(workDir), 1500);
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
