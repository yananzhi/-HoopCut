package app.hoopcut.local;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.Log;

import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.audio.GainProcessor;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Exports selected ranges with Media3 Transformer. Depending on {@link Mode}, the encoded
 * H.264/AAC MP4s are either published as videos (Movies/篮刻), packaged as Live Photo pairs
 * (DCIM/篮刻, same-stem JPG + MOV), or packaged as Motion Photo 1.0 single JPEGs
 * (Pictures/篮刻, filename ends with MP.jpg). Fades, clipping, merging and cancellation match
 * the desktop exporter.
 */
@OptIn(markerClass = UnstableApi.class)
final class Exporter {
    private static final String TAG = "HoopCut";
    private static final String ALBUM = "篮刻";
    private static final String MOVIES = Environment.DIRECTORY_MOVIES + "/" + ALBUM;
    private static final String PICTURES = Environment.DIRECTORY_PICTURES + "/" + ALBUM;
    private static final String DCIM = Environment.DIRECTORY_DCIM + "/" + ALBUM;

    enum Mode { VIDEO, LIVE_PHOTO, MOTION_PHOTO }

    interface Listener {
        void onProgress(int percent, String message);
        void onSuccess(List<Uri> outputs, String description, int count);
        void onError(String message);
        void onCancelled();
    }

    private static final class Cancelled extends Exception {}

    private static final class Still {
        final byte[] jpeg;
        final double timeSeconds;
        Still(byte[] jpeg, double timeSeconds) { this.jpeg = jpeg; this.timeSeconds = timeSeconds; }
    }

    private static final class DynamicItem {
        final File jpg;
        final File mov;
        DynamicItem(File jpg, File mov) { this.jpg = jpg; this.mov = mov; }
    }

    private final Context context;
    private final Uri source;
    private final String stem;
    private final List<long[]> clips = new ArrayList<>();
    private final boolean separate;
    private final Mode mode;
    private final AudioSettings audio;
    private final long[] coversMs;
    private final boolean sourceHasAudio;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final File workDir;
    private final List<File> outputs = new ArrayList<>();
    private Transformer transformer;
    private int clipIndex;
    private int lastPercent = -1;
    private long lastProgressAt;
    private volatile boolean cancelRequested;
    private volatile boolean publishing;
    private boolean terminal;

    /**
     * @param rangesSec non-overlapping ranges for a merged highlight reel, or one range per kept
     *                  hit when {@code separate} is true.
     */
    Exporter(Context context, Uri source, String stem, List<double[]> rangesSec, boolean separate,
             long durationMs, Listener listener) {
        this(context, source, stem, rangesSec, separate, durationMs, Mode.VIDEO, listener);
    }

    Exporter(Context context, Uri source, String stem, List<double[]> rangesSec, boolean separate,
             long durationMs, Mode mode, Listener listener) {
        this(context, source, stem, rangesSec, separate, durationMs, mode, null, null, true, listener);
    }

    /**
     * @param audio custom audio settings (nullable = only original audio)
     * @param coversMs per-item cover time in that output's timeline (ms); absent/-1 = old midpoint rule
     * @param sourceHasAudio whether the source video has an audio track
     */
    Exporter(Context context, Uri source, String stem, List<double[]> rangesSec, boolean separate,
             long durationMs, Mode mode, AudioSettings audio, long[] coversMs, boolean sourceHasAudio,
             Listener listener) {
        this.context = context.getApplicationContext();
        this.source = source;
        this.stem = cleanName(stem);
        this.separate = separate;
        this.mode = mode == null ? Mode.VIDEO : mode;
        this.audio = audio == null ? null : audio.normalized();
        this.coversMs = coversMs;
        this.sourceHasAudio = sourceHasAudio;
        this.listener = listener;
        for (double[] range : rangesSec) {
            long start = Math.max(0, Math.round(range[0] * 1000));
            long end = Math.min(durationMs, Math.round(range[1] * 1000));
            if (end > start) clips.add(new long[]{start, end});
        }
        this.workDir = new File(this.context.getCacheDir(), "export-" + System.nanoTime());
    }

    void start() {
        if (clips.isEmpty()) {
            fail("请至少选择一个有效片段。");
            return;
        }
        if (!workDir.isDirectory() && !workDir.mkdirs()) {
            fail("无法创建临时目录，请检查存储空间。");
            return;
        }
        try {
            prepareAudio();
            if (separate) {
                clipIndex = 0;
                startClip();
            } else {
                Composition composition = buildComposition(clips, false);
                File out = new File(workDir, "highlights.mp4");
                outputs.add(out);
                progress(1, encodeTitle());
                transformer = newTransformer();
                transformer.start(composition, out.getAbsolutePath());
                main.postDelayed(poller, 120);
            }
        } catch (AudioSettings.AudioException e) {
            fail(e.getMessage());
        } catch (RuntimeException e) {
            fail(friendly(e));
        }
    }

    private Transformer newTransformer() {
        return new Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(new Transformer.Listener() {
                    @Override public void onCompleted(Composition composition, ExportResult result) {
                        completed();
                    }

                    @Override public void onError(Composition composition, ExportResult result, ExportException e) {
                        failed(e);
                    }
                })
                .build();
    }

    private EditedMediaItem editedItem(long[] clip, float originalGain) {
        MediaItem item = new MediaItem.Builder()
                .setUri(source)
                .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clip[0])
                        .setEndPositionMs(clip[1])
                        .build())
                .build();
        EditedMediaItem.Builder builder = new EditedMediaItem.Builder(item);
        if (Math.abs(originalGain - 1f) > 1e-6f) {
            builder.setEffects(new Effects(Collections.singletonList(
                    new GainProcessor(new ConstantGainProvider(originalGain))), Collections.emptyList()));
        }
        return builder.build();
    }

    private void startClip() {
        try {
            File out = new File(workDir, String.format(Locale.US, "clip-%03d.mp4", clipIndex + 1));
            outputs.add(out);
            long[] clip = clips.get(clipIndex);
            Composition composition = buildComposition(Collections.singletonList(clip), true);
            progress(clipPercent(clipIndex, 0), clipMessage());
            transformer = newTransformer();
            transformer.start(composition, out.getAbsolutePath());
            main.postDelayed(poller, 120);
        } catch (AudioSettings.AudioException e) {
            fail(e.getMessage());
        } catch (RuntimeException e) {
            fail(friendly(e));
        }
    }

    private void prepareAudio() throws AudioSettings.AudioException {
        if (audio == null || !audio.usesCustom()) return;
        File file = new File(audio.file);
        if (!file.isFile()) {
            throw new AudioSettings.AudioException("音频文件不存在，请重新选择音频或改用原声。");
        }
        if (audio.duration <= 0) {
            MediaMetadataRetriever retriever = new MediaMetadataRetriever();
            try {
                retriever.setDataSource(file.getAbsolutePath());
                String duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (duration != null) audio.duration = Long.parseLong(duration) / 1000.0;
            } catch (Exception e) {
                throw new AudioSettings.AudioException("音频无法解码，请重新选择或改用原声。");
            } finally {
                try { retriever.release(); } catch (Exception ignored) {}
            }
        }
        if (audio.duration <= 0) {
            throw new AudioSettings.AudioException("音频无法解码，请重新选择或改用原声。");
        }
    }

    /** Streaming gain at a constant level (original-track volume while mixing). */
    private static final class ConstantGainProvider implements GainProcessor.GainProvider {
        private final float gain;
        ConstantGainProvider(float gain) { this.gain = gain; }
        @Override public float getGainFactorAtSamplePosition(long samplePosition, int sampleRate) { return gain; }
        @Override public long isUnityUntil(long samplePosition, int sampleRate) {
            return Math.abs(gain - 1f) < 1e-6f ? Long.MAX_VALUE : samplePosition;
        }
    }

    /** Linear fade-out envelope over the last fadeLengthSec of one audio item. */
    private static final class EnvelopeGainProvider implements GainProcessor.GainProvider {
        private final float gain;
        private final float fadeStartSec;
        private final float fadeLengthSec;
        EnvelopeGainProvider(float gain, float fadeStartSec, float fadeLengthSec) {
            this.gain = gain;
            this.fadeStartSec = Math.max(0f, fadeStartSec);
            this.fadeLengthSec = Math.max(0f, fadeLengthSec);
        }
        @Override public float getGainFactorAtSamplePosition(long samplePosition, int sampleRate) {
            if (fadeLengthSec <= 0f || sampleRate <= 0) return gain;
            float t = samplePosition / (float) sampleRate;
            if (t <= fadeStartSec) return gain;
            float k = 1f - (t - fadeStartSec) / fadeLengthSec;
            return gain * Math.max(0f, Math.min(1f, k));
        }
        @Override public long isUnityUntil(long samplePosition, int sampleRate) {
            if (Math.abs(gain - 1f) > 1e-6f) return samplePosition;
            if (fadeLengthSec <= 0f) return Long.MAX_VALUE;
            return Math.round((double) fadeStartSec * Math.max(1, sampleRate));
        }
    }

    private Composition buildComposition(List<long[]> pieceClips, boolean perHit)
            throws AudioSettings.AudioException {
        boolean custom = audio != null && audio.usesCustom();
        boolean replaceOriginal = custom && AudioSettings.MODE_REPLACE.equals(audio.mode);
        boolean keepOriginal = !(custom && (replaceOriginal || !sourceHasAudio));
        float origGain = 1f;
        if (keepOriginal && custom && audio.originalVolume != 100) {
            origGain = audio.originalVolume / 100f;
        }
        List<EditedMediaItem> items = new ArrayList<>();
        for (long[] clip : pieceClips) items.add(editedItem(clip, origGain));
        EditedMediaItemSequence mainSeq = keepOriginal
                ? EditedMediaItemSequence.withAudioAndVideoFrom(items)
                : EditedMediaItemSequence.withVideoFrom(items);
        if (!custom) {
            return new Composition.Builder(mainSeq).build();
        }
        double sourceStart = pieceClips.get(0)[0] / 1000.0;
        double duration = 0;
        for (long[] clip : pieceClips) duration += (clip[1] - clip[0]) / 1000.0;
        AudioSettings.Plan plan = AudioSettings.planPiece(audio, perHit, sourceStart, duration,
                audio.duration, sourceHasAudio);
        if (!plan.active) {
            return new Composition.Builder(mainSeq).build();
        }
        EditedMediaItemSequence audioSeq = buildAudioSequence(plan);
        Composition.Builder builder = new Composition.Builder(mainSeq, audioSeq);
        if (plan.looped && plan.fade > 0.0) {
            // Looping items repeat, so fade the composed track at the end of the whole piece.
            GainProcessor gain = new GainProcessor(new EnvelopeGainProvider(1f,
                    (float) (plan.videoDuration - plan.fade), (float) plan.fade));
            builder.setEffects(new Effects(Collections.singletonList(gain), Collections.emptyList()));
        }
        return builder.build();
    }

    private EditedMediaItemSequence buildAudioSequence(AudioSettings.Plan plan) {
        float volume = audio.audioVolume / 100f;
        long startMs = Math.max(0L, Math.round(plan.audioStart * 1000.0));
        long endMs = Math.max(startMs + 20L, Math.round(plan.audioEnd * 1000.0));
        MediaItem audioItem = new MediaItem.Builder()
                .setUri(Uri.fromFile(new File(audio.file)))
                .setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(startMs)
                        .setEndPositionMs(endMs)
                        .build())
                .build();
        float fadeStartInItem = (float) Math.max(0.0, plan.fadeStart - plan.lead);
        GainProcessor.GainProvider gainProvider = plan.looped
                ? new ConstantGainProvider(volume)
                : new EnvelopeGainProvider(volume, fadeStartInItem, (float) plan.fade);
        EditedMediaItem item = new EditedMediaItem.Builder(audioItem)
                .setRemoveVideo(true)
                .setEffects(new Effects(Collections.singletonList(new GainProcessor(gainProvider)),
                        Collections.emptyList()))
                .build();
        EditedMediaItemSequence.Builder builder =
                new EditedMediaItemSequence.Builder(Collections.singleton(C.TRACK_TYPE_AUDIO));
        if (plan.lead > 0.03) {
            builder.addGap(Math.round(plan.lead * 1_000_000.0));
        }
        builder.addItem(item);
        if (plan.looped) builder.setIsLooping(true);
        return builder.build();
    }

    private String encodeTitle() {
        if (mode == Mode.LIVE_PHOTO) return "正在生成 Live Photo 画面";
        if (mode == Mode.MOTION_PHOTO) return "正在生成 Motion Photo 画面";
        return "正在导出集锦";
    }

    private String clipMessage() {
        if (mode == Mode.VIDEO) return "正在导出第 " + (clipIndex + 1) + " / " + clips.size() + " 个进球";
        return "正在生成第 " + (clipIndex + 1) + " / " + clips.size() + " 个进球画面";
    }

    private int encodeLimit() {
        return mode == Mode.VIDEO ? 96 : 84;
    }

    private int clipPercent(int index, int progress) {
        double share = (index + Math.max(0, Math.min(100, progress)) / 100.0) / clips.size();
        int limit = encodeLimit();
        return (int) Math.max(1, Math.min(limit, Math.round(share * limit)));
    }

    private final Runnable poller = new Runnable() {
        @Override public void run() {
            if (terminal || transformer == null || cancelRequested) return;
            ProgressHolder holder = new ProgressHolder();
            int state = transformer.getProgress(holder);
            if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                int p = Math.max(0, Math.min(100, holder.progress));
                int limit = encodeLimit();
                if (separate) progress(clipPercent(clipIndex, p), clipMessage());
                else progress(Math.min(limit, 1 + p * (limit - 1) / 100), encodeTitle());
            }
            main.postDelayed(this, 120);
        }
    };

    private void completed() {
        if (terminal || cancelRequested) return;
        if (separate && clipIndex < clips.size() - 1) {
            clipIndex++;
            transformer = null;
            startClip();
            return;
        }
        transformer = null;
        publishing = true;
        if (mode == Mode.VIDEO) progress(98, separate ? "正在保存片段到相册" : "正在保存到相册");
        else progress(84, mode == Mode.LIVE_PHOTO ? "正在封装 Live Photo" : "正在封装 Motion Photo");
        final List<File> files = new ArrayList<>(outputs);
        Thread publish = new Thread(() -> {
            try {
                PublishResult result = mode == Mode.VIDEO ? publish(files) : publishDynamic(files);
                main.post(() -> {
                    if (terminal) return;
                    if (cancelRequested) { finishCancelled(); return; }
                    terminal = true;
                    cleanupLater();
                    listener.onProgress(100, doneMessage());
                    listener.onSuccess(result.uris, result.description, result.uris.size());
                });
            } catch (Cancelled cancelled) {
                main.post(this::finishCancelled);
            } catch (Exception e) {
                Log.w(TAG, "publish failed", e);
                main.post(() -> fail(exportErrorPrefix() + shortMessage(e)));
            }
        }, "hoopcut-publish");
        publish.start();
    }

    private String doneMessage() {
        if (mode == Mode.LIVE_PHOTO) return "Live Photo 已导出";
        if (mode == Mode.MOTION_PHOTO) return "Motion Photo 已导出";
        return separate ? "片段已导出" : "集锦已导出";
    }

    private String exportErrorPrefix() {
        if (mode == Mode.LIVE_PHOTO) return "Live Photo 导出失败：";
        if (mode == Mode.MOTION_PHOTO) return "Motion Photo 导出失败：";
        return "保存导出的视频失败：";
    }

    private void failed(ExportException e) {
        if (terminal || cancelRequested) return;
        Log.w(TAG, "export failed", e);
        String prefix = mode == Mode.VIDEO ? "视频导出失败" : "动态照片画面生成失败";
        fail(prefix + "（" + e.getErrorCodeName() + "）。请检查存储空间，或尝试其他视频。"
                + detail(e));
    }

    private void progress(int percent, String message) {
        if (terminal) return;
        percent = Math.max(0, Math.min(99, percent));
        long now = System.nanoTime();
        if (percent == lastPercent && percent < 99 && now - lastProgressAt < 150_000_000L) return;
        lastPercent = percent;
        lastProgressAt = now;
        listener.onProgress(percent, message);
    }

    /** Cancels the running transformation or publish step. Exactly one terminal callback follows. */
    void cancel() {
        if (terminal) return;
        cancelRequested = true;
        Transformer running = transformer;
        transformer = null;
        if (running != null) {
            try { running.cancel(); } catch (RuntimeException ignored) {}
        }
        main.removeCallbacks(poller);
        if (!publishing) finishCancelled();
    }

    private void finishCancelled() {
        if (terminal) return;
        terminal = true;
        cleanupLater();
        listener.onCancelled();
    }

    private void fail(String message) {
        if (terminal) return;
        terminal = true;
        cleanupLater();
        listener.onError(message.length() > 600 ? message.substring(0, 600) : message);
    }

    private void cleanupLater() {
        main.postDelayed(() -> deleteTree(workDir), 1500);
    }

    // ---- MediaStore publishing ----

    private static final class PublishResult {
        final List<Uri> uris;
        final String description;

        PublishResult(List<Uri> uris, String description) {
            this.uris = uris;
            this.description = description;
        }
    }

    private PublishResult publish(List<File> files) throws Exception {
        ContentResolver resolver = context.getContentResolver();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String folder = stem + "-进球-" + stamp;
        String relative = separate ? MOVIES + "/" + folder : MOVIES;
        boolean nested = separate;
        List<Uri> uris = new ArrayList<>();
        String firstRel = null, firstDisplay = null;
        try {
            for (int i = 0; i < files.size(); i++) {
                if (cancelRequested) throw new Cancelled();
                String name = separate
                        ? String.format(Locale.US, "进球-%03d.mp4", i + 1)
                        : stem + "-集锦.mp4";
                Uri uri = null;
                if (separate && !nested) {
                    name = folder + "-" + String.format(Locale.US, "%03d", i + 1) + ".mp4";
                    uri = insertPending(resolver, MOVIES, name);
                } else {
                    try {
                        uri = insertPending(resolver, relative, name);
                    } catch (RuntimeException e) {
                        if (!separate) throw e;
                        Log.w(TAG, "nested relative path rejected, falling back to album root", e);
                    }
                    if (uri == null && separate) {
                        nested = false;
                        name = folder + "-" + String.format(Locale.US, "%03d", i + 1) + ".mp4";
                        uri = insertPending(resolver, MOVIES, name);
                    }
                }
                if (uri == null) throw new IOException("无法在相册中创建视频文件");
                uris.add(uri);
                try {
                    copyToUri(files.get(i), resolver, uri);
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
                listener.onProgress(98, separate
                        ? "正在保存片段 " + (i + 1) + " / " + files.size()
                        : "正在保存到相册");
            }
        } catch (Exception e) {
            for (Uri uri : uris) {
                try { resolver.delete(uri, null, null); } catch (Exception ignored) {}
            }
            throw e;
        }
        String place = firstRel != null ? firstRel : relative;
        if (place.startsWith(Environment.DIRECTORY_MOVIES + "/")) {
            place = "电影/" + place.substring(Environment.DIRECTORY_MOVIES.length() + 1);
        }
        if (!place.endsWith("/")) place += "/";
        String description = separate
                ? place + "（共 " + files.size() + " 个片段）"
                : place + firstDisplay;
        return new PublishResult(uris, description);
    }

    // ---- Live Photo / Motion Photo packaging & publishing ----

    private PublishResult publishDynamic(List<File> files) throws Exception {
        final int n = files.size();
        List<DynamicItem> items = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (cancelRequested) throw new Cancelled();
            progress(84 + (int) Math.round(8.0 * i / Math.max(1, n)),
                    (mode == Mode.LIVE_PHOTO ? "正在封装 Live Photo " : "正在封装 Motion Photo ")
                            + (i + 1) + " / " + n);
            File mp4 = files.get(i);
            // UI-selected cover times (in each output's timeline) override the old midpoint rule.
            long requestedMs;
            if (coversMs != null && coversMs.length > i && coversMs[i] >= 0) {
                requestedMs = coversMs[i];
            } else if (separate) {
                requestedMs = -1L;
            } else {
                requestedMs = Math.max(1L, clips.get(0)[1] - clips.get(0)[0]) / 2L;
            }
            Still still = extractStill(mp4, requestedMs);
            if (mode == Mode.LIVE_PHOTO) {
                String assetId = LivePhotoPackager.newAssetId();
                Date now = new Date();
                byte[] jpeg = LivePhotoPackager.addLivePhotoExif(still.jpeg, assetId, now);
                byte[] mov = LivePhotoPackager.buildLivePhotoMovie(
                        Files.readAllBytes(mp4.toPath()), assetId, still.timeSeconds, now);
                File jpgFile = new File(workDir, "live-" + (i + 1) + ".jpg");
                File movFile = new File(workDir, "live-" + (i + 1) + ".mov");
                Files.write(jpgFile.toPath(), jpeg);
                Files.write(movFile.toPath(), mov);
                items.add(new DynamicItem(jpgFile, movFile));
            } else {
                File stillFile = new File(workDir, "still-" + (i + 1) + ".jpg");
                Files.write(stillFile.toPath(), still.jpeg);
                File out = new File(workDir, "motion-" + (i + 1) + "MP.jpg");
                MotionPhotoPackager.pack(stillFile, mp4, out,
                        Math.round(still.timeSeconds * 1_000_000.0));
                items.add(new DynamicItem(out, null));
            }
        }
        if (cancelRequested) throw new Cancelled();
        progress(93, "正在保存到相册");
        return mode == Mode.LIVE_PHOTO ? publishLivePhotos(items) : publishMotionPhotos(items);
    }

    private Still extractStill(File mp4, long requestedMs) throws IOException {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        Bitmap bitmap = null;
        try {
            retriever.setDataSource(mp4.getAbsolutePath());
            String durationText = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            long durationMs = 0;
            try {
                if (durationText != null) durationMs = Long.parseLong(durationText);
            } catch (NumberFormatException ignored) {}
            if (durationMs <= 0) durationMs = Math.max(1, clips.get(0)[1] - clips.get(0)[0]);
            long coverMs = requestedMs >= 0 ? requestedMs : durationMs / 2;
            coverMs = Math.max(0, Math.min(coverMs, Math.max(0, durationMs - 50)));
            long coverUs = coverMs * 1000;
            bitmap = retriever.getFrameAtTime(coverUs, MediaMetadataRetriever.OPTION_CLOSEST);
            if (bitmap == null) {
                bitmap = retriever.getFrameAtTime(coverUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            }
            if (bitmap == null) bitmap = retriever.getFrameAtTime();
            if (bitmap == null) throw new IOException("无法从导出的画面中提取封面帧");
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream(128 * 1024);
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, jpeg)) {
                throw new IOException("封面帧 JPEG 编码失败");
            }
            return new Still(jpeg.toByteArray(), coverMs / 1000.0);
        } finally {
            if (bitmap != null) bitmap.recycle();
            try { retriever.release(); } catch (Exception ignored) {}
        }
    }

    private PublishResult publishMotionPhotos(List<DynamicItem> items) throws Exception {
        ContentResolver resolver = context.getContentResolver();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String folder = stem + "-进球-" + stamp;
        String relative = separate ? PICTURES + "/" + folder : PICTURES;
        boolean nested = separate;
        List<Uri> uris = new ArrayList<>();
        String firstRel = null, firstDisplay = null;
        try {
            for (int i = 0; i < items.size(); i++) {
                if (cancelRequested) throw new Cancelled();
                String number = String.format(Locale.US, "%03d", i + 1);
                String name = separate ? "进球-" + number + "MP.jpg" : stem + "-集锦MP.jpg";
                Uri uri = null;
                if (separate && !nested) {
                    name = folder + "-" + number + "MP.jpg";
                    uri = insertPending(resolver, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                            PICTURES, name, "image/jpeg");
                } else {
                    try {
                        uri = insertPending(resolver, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                                relative, name, "image/jpeg");
                    } catch (RuntimeException e) {
                        if (!separate) throw e;
                        Log.w(TAG, "nested relative path rejected, falling back to album root", e);
                    }
                    if (uri == null && separate) {
                        nested = false;
                        name = folder + "-" + number + "MP.jpg";
                        uri = insertPending(resolver, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                                PICTURES, name, "image/jpeg");
                    }
                }
                if (uri == null) throw new IOException("无法在相册中创建 Motion Photo 文件");
                uris.add(uri);
                try {
                    copyToUri(items.get(i).jpg, resolver, uri);
                    markReady(resolver, uri);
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
                progress(95 + (int) Math.round(3.0 * (i + 1) / items.size()),
                        separate ? "正在保存 Motion Photo " + (i + 1) + " / " + items.size()
                                : "正在保存到相册");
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
                ? place + "（共 " + items.size() + " 张 Motion Photo）"
                : place + firstDisplay;
        return new PublishResult(uris, description);
    }

    private PublishResult publishLivePhotos(List<DynamicItem> items) throws Exception {
        ContentResolver resolver = context.getContentResolver();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        String folder = stem + "-进球-" + stamp;
        boolean nested = separate;
        List<Uri> uris = new ArrayList<>();
        List<Uri> allInserted = new ArrayList<>();
        String firstRel = null, firstPair = null;
        String lastRelative = DCIM;
        try {
            for (int i = 0; i < items.size(); i++) {
                if (cancelRequested) throw new Cancelled();
                String number = String.format(Locale.US, "%03d", i + 1);
                Uri[] pair;
                String base;
                if (separate && nested) {
                    base = "进球-" + number;
                    try {
                        pair = insertLivePair(resolver, DCIM + "/" + folder, base);
                        lastRelative = DCIM + "/" + folder;
                    } catch (RuntimeException e) {
                        Log.w(TAG, "nested relative path rejected, falling back to album root", e);
                        nested = false;
                        base = folder + "-" + number;
                        pair = insertLivePair(resolver, DCIM, base);
                        lastRelative = DCIM;
                    }
                } else if (separate) {
                    base = folder + "-" + number;
                    pair = insertLivePair(resolver, DCIM, base);
                    lastRelative = DCIM;
                } else {
                    base = stem + "-集锦";
                    pair = insertLivePair(resolver, DCIM, base);
                    lastRelative = DCIM;
                }
                allInserted.add(pair[0]);
                allInserted.add(pair[1]);
                try {
                    copyToUri(items.get(i).jpg, resolver, pair[0]);
                    markReady(resolver, pair[0]);
                    copyToUri(items.get(i).mov, resolver, pair[1]);
                    markReady(resolver, pair[1]);
                } catch (Exception e) {
                    for (Uri uri : pair) {
                        try { resolver.delete(uri, null, null); allInserted.remove(uri); } catch (Exception ignored) {}
                    }
                    throw e;
                }
                uris.add(pair[0]);
                if (i == 0) {
                    String[] info = queryInfo(resolver, pair[0]);
                    firstRel = info[0];
                    firstPair = base + ".jpg + " + base + ".mov";
                }
                progress(95 + (int) Math.round(3.0 * (i + 1) / items.size()),
                        separate ? "正在保存 Live Photo " + (i + 1) + " / " + items.size()
                                : "正在保存到相册");
            }
        } catch (Exception e) {
            cleanupUris(resolver, allInserted);
            throw e;
        }
        // Only the first JPG URI per pair is returned for the success dialog's "查看" action.
        String place = firstRel != null ? firstRel : lastRelative;
        if (place.startsWith(Environment.DIRECTORY_DCIM + "/")) {
            place = "手机存储/" + place;
        }
        if (!place.endsWith("/")) place += "/";
        String description = separate
                ? place + "（共 " + items.size() + " 组 Live Photo）"
                : place + firstPair;
        return new PublishResult(uris, description);
    }

    private Uri[] insertLivePair(ContentResolver resolver, String relative, String base)
            throws IOException {
        Uri jpg = null, mov = null;
        try {
            jpg = insertPending(resolver, MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    relative, base + ".jpg", "image/jpeg");
            if (jpg == null) throw new IOException("无法在相册中创建 Live Photo 图片文件");
            mov = insertPending(resolver, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    relative, base + ".mov", "video/quicktime");
            if (mov == null) throw new IOException("无法在相册中创建 Live Photo 视频文件");
            return new Uri[]{jpg, mov};
        } catch (RuntimeException | IOException e) {
            if (jpg != null) try { resolver.delete(jpg, null, null); } catch (Exception ignored) {}
            if (mov != null) try { resolver.delete(mov, null, null); } catch (Exception ignored) {}
            throw e;
        }
    }

    private static void markReady(ContentResolver resolver, Uri uri) {
        ContentValues done = new ContentValues();
        done.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(uri, done, null, null);
    }

    private static void cleanupUris(ContentResolver resolver, List<Uri> uris) {
        for (Uri uri : uris) {
            try { resolver.delete(uri, null, null); } catch (Exception ignored) {}
        }
    }

    private Uri insertPending(ContentResolver resolver, String relative, String name) {
        return insertPending(resolver, MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                relative, name, "video/mp4");
    }

    private Uri insertPending(ContentResolver resolver, Uri collection, String relative, String name, String mime) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relative.endsWith("/") ? relative : relative + "/");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        return resolver.insert(collection, values);
    }

    private void copyToUri(File file, ContentResolver resolver, Uri uri) throws Exception {
        try (InputStream in = new FileInputStream(file);
             OutputStream out = resolver.openOutputStream(uri, "w")) {
            if (out == null) throw new IOException("无法写入相册");
            byte[] buffer = new byte[256 * 1024];
            for (int n; (n = in.read(buffer)) != -1; ) {
                if (cancelRequested) throw new Cancelled();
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

    static String cleanName(String name) {
        if (name == null) return "视频";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 32 || "\\/:*?\"<>|".indexOf(c) >= 0) out.append('_');
            else out.append(c);
        }
        String text = out.toString().trim();
        while (text.startsWith(".")) text = text.substring(1);
        if (text.length() > 60) text = text.substring(0, 60).trim();
        return text.isEmpty() ? "视频" : text;
    }

    private static String friendly(RuntimeException e) {
        return "无法开始导出：" + shortMessage(e);
    }

    private static String shortMessage(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.isEmpty()) message = e.getClass().getSimpleName();
        return message.length() > 300 ? message.substring(0, 300) : message;
    }

    private static String detail(Throwable e) {
        Throwable cause = e.getCause();
        if (cause == null) return "";
        String message = shortMessage(cause);
        return message.isEmpty() ? "" : "\n" + message;
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
