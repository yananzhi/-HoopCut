package app.hoopcut.local;

import android.content.Context;
import android.graphics.Rect;
import android.media.Image;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/**
 * Android YOLOv8n two-stage scanner matching the desktop final profile:
 * fixed-time coarse scan (0.2 s) -> merged candidate windows -> fixed-time refine
 * (0.08 s, hoop-centered square crop when fixed mode) -> YOLOv8n crossing rules.
 */
final class VideoScan {
    record Video(long durationMs, int width, int height, int rotation, String codec, boolean hasAudio) {
        boolean sideways() { return rotation == 90 || rotation == 270; }
        int displayWidth() { return sideways() ? height : width; }
        int displayHeight() { return sideways() ? width : height; }
    }

    interface Progress {
        void update(int percent, String detail);
    }

    private interface FrameHandler {
        void onFormat(MediaFormat format, double fps) throws Exception;
        void onFrame(Image image, MediaFormat color, double seconds) throws Exception;
    }

    private static final String MODEL = "yolov8n_ball_hoop.onnx";
    private static final long MODEL_BYTES = 12_238_921L;
    private static final double DEFAULT_FPS = 30.0;

    static Video inspect(Context context, Uri source) throws IOException {
        long duration, width, height;
        int rotation;
        try (MediaMetadataRetriever reader = new MediaMetadataRetriever()) {
            reader.setDataSource(context, source);
            duration = meta(reader, MediaMetadataRetriever.METADATA_KEY_DURATION);
            width = meta(reader, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            height = meta(reader, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            rotation = Math.floorMod((int) meta(reader, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION), 360);
            if (duration <= 0 || width <= 0 || height <= 0) throw new IOException("无法读取视频，请试试 MP4 格式。");
        } catch (RuntimeException e) {
            throw new IOException("无法读取视频，请试试 MP4 格式。", e);
        }
        String codec = "VIDEO";
        boolean audio = false;
        long trackUs = 0;
        MediaExtractor probe = new MediaExtractor();
        try {
            probe.setDataSource(context, source, null);
            for (int i = 0; i < probe.getTrackCount(); i++) {
                MediaFormat track = probe.getTrackFormat(i);
                String mime = track.getString(MediaFormat.KEY_MIME);
                if (mime == null) continue;
                if (mime.startsWith("video/")) {
                    if (codec.equals("VIDEO")) {
                        codec = codecName(mime);
                        if (track.containsKey(MediaFormat.KEY_DURATION)) trackUs = track.getLong(MediaFormat.KEY_DURATION);
                    }
                } else if (mime.startsWith("audio/")) {
                    audio = true;
                }
            }
        } catch (Exception ignored) {
        } finally {
            probe.release();
        }
        // Like ffprobe in media.py, prefer the video stream's own duration over the container's
        // (which may include a longer audio tail). Keep the container value if the track value is odd.
        if (trackUs > 0) {
            long trackMs = Math.round(trackUs / 1000.0);
            if (trackMs > 200 && Math.abs(trackMs - duration) <= Math.max(2000, duration / 4)) duration = trackMs;
        }
        return new Video(duration, (int) width, (int) height, rotation, codec, audio);
    }

    private static String codecName(String mime) {
        switch (mime) {
            case "video/avc": case "video/x-vnd.on2.vp8": return mime.contains("vp8") ? "VP8" : "H264";
            case "video/hevc": return "HEVC";
            case "video/x-vnd.on2.vp9": return "VP9";
            case "video/av01": return "AV1";
            case "video/mp4v-es": return "MP4V";
            case "video/3gpp": return "H263";
            case "video/mpeg2": return "MPEG2";
            case "video/x-ms-wmv": return "WMV";
            default:
                int slash = mime.indexOf('/');
                String tail = slash >= 0 ? mime.substring(slash + 1) : mime;
                return tail.toUpperCase(java.util.Locale.US);
        }
    }

    private static long meta(MediaMetadataRetriever reader, int key) {
        String value = reader.extractMetadata(key);
        return value == null ? 0 : Long.parseLong(value);
    }

    static List<Shots.Event> analyze(Context context, Uri source, Video metadata, Shots.Mode mode,
                                     BooleanSupplier cancelled, Progress progress) throws Exception {
        progress.update(0, "正在载入 YOLOv8n 模型");
        try (BasketballModel model = new BasketballModel(localModel(context, cancelled))) {
            checkCancelled(cancelled);
            try {
                return scan(context, source, metadata, mode, cancelled, progress, model, false);
            } catch (DecoderFailure first) {
                if (cancelled.getAsBoolean()) throw new CancellationException();
                progress.update(0, "正在使用兼容解码器重试");
                return scan(context, source, metadata, mode, cancelled, progress, model, true);
            }
        }
    }

    private static String localModel(Context context, BooleanSupplier cancelled) throws IOException {
        File directory = new File(context.getNoBackupFilesDir(), "models");
        Files.createDirectories(directory.toPath());
        File model = new File(directory, MODEL);
        if (model.length() == MODEL_BYTES) return model.getAbsolutePath();
        File staging = new File(directory, MODEL + ".part");
        try (InputStream input = context.getAssets().open(MODEL);
             var output = Files.newOutputStream(staging.toPath())) {
            byte[] buffer = new byte[1024 * 1024];
            for (int n; (n = input.read(buffer)) != -1; ) {
                checkCancelled(cancelled);
                output.write(buffer, 0, n);
            }
            if (staging.length() != MODEL_BYTES) throw new IOException("内置模型文件不完整。");
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(staging.toPath());
            throw e;
        }
        Files.move(staging.toPath(), model.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return model.getAbsolutePath();
    }

    private static List<Shots.Event> scan(Context context, Uri source, Video metadata, Shots.Mode mode,
                                          BooleanSupplier cancelled, Progress progress, BasketballModel model,
                                          boolean software) throws Exception {
        CoarseScan coarse = new CoarseScan(metadata, mode, model, cancelled, progress);
        decodePass(context, source, metadata, software, cancelled, coarse);
        List<Shots.Window> windows = coarse.windows();
        List<Shots.Event> coarseEvents = coarse.events();
        if (windows.isEmpty()) {
            progress.update(100, "分析完成 · 粗扫没有找到靠近篮筐的候选");
            return Shots.deduplicate(coarseEvents);
        }

        RefineScan refine = new RefineScan(metadata, mode, windows, model, cancelled, progress);
        decodePass(context, source, metadata, software, cancelled, refine);
        List<Shots.Event> refined = refine.events();
        List<Shots.Event> combined = new ArrayList<>(refined);
        // Retain coarse-only events as review candidates when refinement did not confirm them.
        for (Shots.Event event : coarseEvents) {
            boolean covered = false;
            for (Shots.Event item : refined) {
                if (Math.abs(event.seconds() - item.seconds()) <= 1.5) { covered = true; break; }
            }
            if (!covered) combined.add(new Shots.Event(event.seconds(), event.score(), "coarse"));
        }
        List<Shots.Event> result = Shots.deduplicate(combined);
        progress.update(100, "分析完成 · " + result.size() + " 个候选");
        return result;
    }

    // ------------------------------------------------------------------ coarse pass

    private static final class CoarseScan implements FrameHandler {
        private final Video video;
        private final Shots.Mode mode;
        private final BasketballModel model;
        private final BooleanSupplier cancelled;
        private final Progress progress;
        private final YoloFrameInput input = new YoloFrameInput();
        private Shots tracker;
        private TimeGridSampler sampler;
        private double durationSec;
        private long lastUpdate;

        CoarseScan(Video video, Shots.Mode mode, BasketballModel model,
                   BooleanSupplier cancelled, Progress progress) {
            this.video = video;
            this.mode = mode;
            this.model = model;
            this.cancelled = cancelled;
            this.progress = progress;
        }

        @Override public void onFormat(MediaFormat format, double fps) {
            durationSec = video.durationMs / 1000.0;
            double step = mode == Shots.Mode.MOVING ? Shots.COARSE_STEP_MOVING : Shots.COARSE_STEP_FIXED;
            tracker = new Shots(mode, step, true);
            sampler = new TimeGridSampler(0, durationSec, step, 0.5 / fps);
        }

        @Override public void onFrame(Image image, MediaFormat colorFormat, double seconds) throws Exception {
            if (!sampler.accept(seconds)) return;
            checkCancelled(cancelled);
            Rect area = image.getCropRect();
            Image.Plane[] planes = image.getPlanes();
            boolean rec709 = isRec709(colorFormat, area);
            boolean fullRange = isFullRange(colorFormat);
            YoloFrameInput.Geometry geometry = input.pack(plane(planes[0]), plane(planes[1]), plane(planes[2]),
                    area.left, area.top, area.width(), area.height(), video.rotation,
                    rec709, fullRange, input.pixels);
            BasketballModel.Result result = model.infer(input, geometry, 0, 0);
            tracker.step(seconds, result.rims(), result.balls());
            long now = System.nanoTime();
            if (now - lastUpdate > 250_000_000L) {
                lastUpdate = now;
                int percent = (int) Math.min(42, 42 * seconds / Math.max(0.001, durationSec));
                progress.update(percent, "YOLOv8n 粗扫 · 已找到 " + tracker.seedCount() + " 个复核点");
            }
        }

        List<Shots.Window> windows() { return tracker.windows(durationSec); }
        List<Shots.Event> events() { return tracker.events(); }
    }

    // ------------------------------------------------------------------ refine pass

    private static final class RefineWindow {
        final Shots.Window window;
        final int number;
        final Shots tracker;
        final TimeGridSampler sampler;
        Shots.Hint localHint;
        boolean done;

        RefineWindow(Shots.Window window, int number, Shots tracker, TimeGridSampler sampler) {
            this.window = window;
            this.number = number;
            this.tracker = tracker;
            this.sampler = sampler;
        }
    }

    private static final class RefineScan implements FrameHandler {
        private final Video video;
        private final Shots.Mode mode;
        private final List<Shots.Window> windows;
        private final BasketballModel model;
        private final BooleanSupplier cancelled;
        private final Progress progress;
        private final YoloFrameInput input = new YoloFrameInput();
        private final List<RefineWindow> states = new ArrayList<>();
        private double halfFrame;
        private int totalSamples = 1;
        private int completedSamples;
        private long lastUpdate;

        RefineScan(Video video, Shots.Mode mode, List<Shots.Window> windows, BasketballModel model,
                   BooleanSupplier cancelled, Progress progress) {
            this.video = video;
            this.mode = mode;
            this.windows = windows;
            this.model = model;
            this.cancelled = cancelled;
            this.progress = progress;
        }

        @Override public void onFormat(MediaFormat format, double fps) {
            halfFrame = 0.5 / fps;
            for (int i = 0; i < windows.size(); i++) {
                Shots.Window window = windows.get(i);
                states.add(new RefineWindow(window, i + 1, new Shots(mode, Shots.REFINE_STEP, false),
                        new TimeGridSampler(window.start, window.end, Shots.REFINE_STEP, halfFrame)));
                totalSamples += Math.max(1, (int) Math.ceil((window.end - window.start) / Shots.REFINE_STEP));
            }
        }

        @Override public void onFrame(Image image, MediaFormat colorFormat, double seconds) throws Exception {
            Rect area = image.getCropRect();
            int rawWidth = area.width(), rawHeight = area.height();
            boolean sideways = video.sideways();
            int displayWidth = sideways ? rawHeight : rawWidth;
            int displayHeight = sideways ? rawWidth : rawHeight;
            boolean rec709 = isRec709(colorFormat, area);
            boolean fullRange = isFullRange(colorFormat);
            Image.Plane[] planes = image.getPlanes();
            for (RefineWindow state : states) {
                if (state.done || !state.sampler.active()) continue;
                if (seconds > state.window.end + halfFrame) {
                    state.done = true;
                    continue;
                }
                if (seconds + halfFrame < state.sampler.nextTarget()) continue;
                if (!state.sampler.accept(seconds)) continue;
                checkCancelled(cancelled);
                Shots.Hint hint = Shots.cropHint(state.window, seconds, mode, state.localHint);
                BasketballModel.Result result;
                if (hint != null) {
                    Shots.Crop crop = Shots.fixedCrop(displayWidth, displayHeight, hint);
                    SourceCrop source = toSourceCrop(crop, video.rotation, rawWidth, rawHeight);
                    YoloFrameInput.Geometry geometry = input.pack(plane(planes[0]), plane(planes[1]), plane(planes[2]),
                            area.left + source.left, area.top + source.top, source.width, source.height,
                            video.rotation, rec709, fullRange, input.pixels);
                    result = model.infer(input, geometry, crop.left(), crop.top());
                    if (result.rims().isEmpty()) {
                        // Stale crop after a camera pan (or a missed hoop box): fall back to the whole frame.
                        YoloFrameInput.Geometry full = input.pack(plane(planes[0]), plane(planes[1]), plane(planes[2]),
                                area.left, area.top, rawWidth, rawHeight, video.rotation, rec709, fullRange, input.pixels);
                        result = model.infer(input, full, 0, 0);
                    }
                } else {
                    YoloFrameInput.Geometry full = input.pack(plane(planes[0]), plane(planes[1]), plane(planes[2]),
                            area.left, area.top, rawWidth, rawHeight, video.rotation, rec709, fullRange, input.pixels);
                    result = model.infer(input, full, 0, 0);
                }
                if (mode != Shots.Mode.FIXED) {
                    state.localHint = Shots.updateLocalHint(state.localHint, result.rims(), seconds,
                            hint != null ? hint : state.localHint);
                }
                state.tracker.step(seconds, result.rims(), result.balls());
                completedSamples++;
                if (!state.sampler.active()) state.done = true;
                long now = System.nanoTime();
                if (now - lastUpdate > 250_000_000L) {
                    lastUpdate = now;
                    int percent = (int) Math.min(98, 44 + 54 * Math.min(1.0,
                            completedSamples / (double) Math.max(1, totalSamples)));
                    progress.update(percent, "精扫第 " + state.number + " / " + windows.size()
                            + " 段 · 已找到 " + refinedCount() + " 个候选");
                }
            }
        }

        private int refinedCount() {
            int count = 0;
            for (RefineWindow state : states) count += state.tracker.count();
            return count;
        }

        List<Shots.Event> events() {
            List<Shots.Event> all = new ArrayList<>();
            for (RefineWindow state : states) all.addAll(state.tracker.events());
            return Shots.deduplicate(all);
        }
    }

    record SourceCrop(int left, int top, int width, int height) {}

    static SourceCrop toSourceCrop(Shots.Crop crop, int rotation, int rawWidth, int rawHeight) {
        int rot = ((rotation % 360) + 360) % 360;
        int size = crop.size();
        return switch (rot) {
            case 90 -> new SourceCrop(crop.top(), rawHeight - (crop.left() + size), size, size);
            case 180 -> new SourceCrop(rawWidth - (crop.left() + size), rawHeight - (crop.top() + size), size, size);
            case 270 -> new SourceCrop(rawWidth - (crop.top() + size), crop.left(), size, size);
            default -> new SourceCrop(crop.left(), crop.top(), size, size);
        };
    }

    // ------------------------------------------------------------------ decoder plumbing

    private static double decodePass(Context context, Uri source, Video video, boolean software,
                                     BooleanSupplier cancelled, FrameHandler handler) throws Exception {
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec decoder = null;
        boolean started = false;
        try {
            try {
                extractor.setDataSource(context, source, null);
            } catch (IOException | RuntimeException e) {
                throw new IOException("无法打开这个视频，请重新选择或转为 H.264 MP4。", e);
            }
            MediaFormat format = selectVideo(extractor);
            double fps = frameRate(format);
            String mime = format.getString(MediaFormat.KEY_MIME);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            // In buffer mode the crop and color planes are raw. Apply container orientation in FrameInput.
            format.setInteger(MediaFormat.KEY_ROTATION, 0);
            try {
                decoder = software ? softwareDecoder(mime, format) : MediaCodec.createDecoderByType(mime);
                decoder.configure(format, null, null, 0);
                decoder.start();
                started = true;
            } catch (DecoderFailure e) {
                throw e;
            } catch (IllegalStateException | IllegalArgumentException | IOException e) {
                throw new DecoderFailure(e);
            }
            handler.onFormat(format, fps);

            MediaCodec.BufferInfo sample = new MediaCodec.BufferInfo();
            long origin = -1;
            long lastFrame = 0, lastActivity = System.nanoTime();
            int decodedFrames = 0;
            boolean inputEnded = false, outputEnded = false;
            MediaFormat color = format;
            while (!outputEnded) {
                checkCancelled(cancelled);
                if (!inputEnded) {
                    int index = decoder.dequeueInputBuffer(2_000);
                    if (index >= 0) {
                        ByteBuffer bytes = decoder.getInputBuffer(index);
                        if (bytes == null) throw new DecoderFailure(null);
                        bytes.clear();
                        int size = extractor.readSampleData(bytes, 0);
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputEnded = true;
                        } else {
                            long pts = extractor.getSampleTime();
                            if (origin < 0) origin = Math.max(0, pts);
                            decoder.queueInputBuffer(index, 0, size, pts, 0);
                            extractor.advance();
                        }
                        lastActivity = System.nanoTime();
                    }
                }
                int index = decoder.dequeueOutputBuffer(sample, 5_000);
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    color = decoder.getOutputFormat();
                    lastActivity = System.nanoTime();
                } else if (index >= 0) {
                    outputEnded = (sample.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    long timestamp = Math.max(0, sample.presentationTimeUs - Math.max(0, origin));
                    try {
                        if (sample.size > 0) {
                            lastFrame = Math.max(lastFrame, timestamp);
                            decodedFrames++;
                            try (Image image = decoder.getOutputImage(index)) {
                                if (image == null || image.getPlanes().length != 3) throw new DecoderFailure(null);
                                handler.onFrame(image, color, timestamp / 1_000_000.0);
                            }
                        }
                    } catch (IllegalStateException | IllegalArgumentException e) {
                        throw new DecoderFailure(e);
                    } finally {
                        decoder.releaseOutputBuffer(index, false);
                    }
                    lastActivity = System.nanoTime();
                }
                if (System.nanoTime() - lastActivity > 12_000_000_000L) throw new DecoderFailure(null);
            }
            long trackUs = format.containsKey(MediaFormat.KEY_DURATION)
                    ? format.getLong(MediaFormat.KEY_DURATION) : 0L;
            long expectedUs = video.durationMs * 1000L;
            if (trackUs > 0) expectedUs = Math.min(expectedUs, trackUs);
            if (decodedFrames == 0 || lastFrame + 2_000_000 < expectedUs) {
                throw new IOException("视频画面未能完整解码，请试试较短的 MP4。");
            }
            return fps;
        } finally {
            if (decoder != null) {
                if (started) {
                    try { decoder.stop(); } catch (IllegalStateException ignored) {}
                }
                decoder.release();
            }
            extractor.release();
        }
    }

    private static double frameRate(MediaFormat format) {
        try {
            if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                float value = format.getFloat(MediaFormat.KEY_FRAME_RATE);
                if (Float.isFinite(value) && value > 0) return value;
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                int value = format.getInteger(MediaFormat.KEY_FRAME_RATE);
                if (value > 0) return value;
            }
        } catch (RuntimeException ignored) {
        }
        return DEFAULT_FPS;
    }

    static MediaFormat selectVideo(MediaExtractor extractor) throws IOException {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("video/")) {
                extractor.selectTrack(i);
                return format;
            }
        }
        throw new IOException("文件中没有视频画面。");
    }

    static MediaCodec softwareDecoder(String mime, MediaFormat format) throws DecoderFailure, IOException {
        String fallback = null;
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (info.isEncoder() || !info.isSoftwareOnly()) continue;
            for (String type : info.getSupportedTypes()) {
                if (!type.equalsIgnoreCase(mime)) continue;
                try {
                    if (info.getCapabilitiesForType(type).isFormatSupported(format)) {
                        return MediaCodec.createByCodecName(info.getName());
                    }
                } catch (RuntimeException ignored) {
                }
                if (fallback == null) fallback = info.getName();
            }
        }
        if (fallback != null) return MediaCodec.createByCodecName(fallback);
        throw new DecoderFailure(null);
    }

    private static boolean isRec709(MediaFormat format, Rect area) {
        int standard = format.getInteger(MediaFormat.KEY_COLOR_STANDARD, 0);
        // Many decoders leave the standard unspecified; SD is usually BT.601, HD and up BT.709.
        return standard == MediaFormat.COLOR_STANDARD_BT709
                || (standard == 0 && Math.max(area.width(), area.height()) >= 720);
    }

    private static boolean isFullRange(MediaFormat format) {
        return format.getInteger(MediaFormat.KEY_COLOR_RANGE, 0) == MediaFormat.COLOR_RANGE_FULL;
    }

    private static FrameInput.Plane plane(Image.Plane p) {
        return new FrameInput.Plane(p.getBuffer(), p.getRowStride(), p.getPixelStride());
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    static final class DecoderFailure extends IOException {
        DecoderFailure(Throwable cause) {
            super("手机无法读取这个视频的画面，请试试 H.264 MP4。", cause);
        }
    }
}
