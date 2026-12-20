package app.hoopcut.local;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.OpenableColumns;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static app.hoopcut.local.Ui.BG;
import static app.hoopcut.local.Ui.DIM;
import static app.hoopcut.local.Ui.LIME;
import static app.hoopcut.local.Ui.LINE;
import static app.hoopcut.local.Ui.PANEL;
import static app.hoopcut.local.Ui.PANEL_2;
import static app.hoopcut.local.Ui.TEXT;
import static app.hoopcut.local.Ui.button;
import static app.hoopcut.local.Ui.dp;
import static app.hoopcut.local.Ui.lp;
import static app.hoopcut.local.Ui.margins;
import static app.hoopcut.local.Ui.round;
import static app.hoopcut.local.Ui.space;
import static app.hoopcut.local.Ui.text;

/**
 * 篮刻 HoopCut Android · UI 1.0. One Activity, single-column phone screens:
 * 引导 → 准备识别 → 识别进度（取消确认 / 中断）→ 进球复核（固定播放器 + 独立列表 / 横屏两栏）→
 * 片段时长精调 → 导出设置 → 声音（自定义配音）→ 检查动态照片 → 导出结果.
 */
public final class MainActivity extends Activity {
    private static final String TAG = "HoopCut";
    private static final int REQ_PICK = 41, REQ_PICK_AUDIO = 42;
    private static final int PAGE_INTRO = 0, PAGE_PREPARE = 1, PAGE_ANALYZE = 2, PAGE_REVIEW = 3,
            PAGE_DETAIL = 4, PAGE_EXPORT = 5, PAGE_SOUND = 6, PAGE_PHOTO = 7;
    private static final String FORMAT_MP4 = "mp4", FORMAT_WEBP = "webp", FORMAT_MOTION = "motion",
            FORMAT_LIVE = "live";
    private static final String[] MODE_LABELS = {"自动", "固定", "跟拍"};
    private static final String[] MODE_HELP = {"自动寻找篮筐", "三脚架 · 半场录像", "手持拍摄 · 实验中"};

    private Handler handler;
    private ExecutorService thumbExecutor;
    private final Map<String, Bitmap> thumbCache = new HashMap<>();
    private final Map<String, float[]> peakCache = new HashMap<>();

    // Window / pages.
    private LinearLayout root;
    private FrameLayout pageHost;
    private final View[] pages = new View[8];
    private int currentPage = PAGE_INTRO;
    private int pageBeforeOverlay = PAGE_INTRO;

    // Shared state.
    private ExoPlayer player;
    private ExoPlayer auditionPlayer;
    private File videoFile;
    private String displayName = "";
    private VideoScan.Video video;
    private boolean hasVideo = false;
    private File draftFile;
    private boolean draftOk = true;
    private boolean hasDraft = false;
    private final List<Hit> events = new ArrayList<>();
    private boolean scanned = false;
    private int before = DraftStore.BEFORE_DEFAULT, after = DraftStore.AFTER_DEFAULT, modeIndex = 0;
    private int filterMode = 0;
    private int selectedHit = -1;
    private String exportFormat = FORMAT_MP4;
    private boolean separate = false;
    private AudioSettings audio = AudioSettings.defaults();
    private int photoBefore = -1, photoAfter = -1, photoCoverHit = 0;
    private double photoCoverOffset = 0.0;
    private boolean photoCoverTouched = false;

    // Review / player.
    private long cursorMs = 0;
    private Long limitMs = null;
    private String previewMode = null;
    private int previewIndex = -1;
    private boolean updatingRows = false;
    private boolean playerErrorShown = false;
    private int undoIndex = -1;
    private Runnable hideUndo;
    private boolean twoPaneMode = false, lowLandscapeMode = false, listExpanded = false;

    // Detail page.
    private int detailHitIndex = -1;
    private int detailBefore = DraftStore.BEFORE_DEFAULT, detailAfter = DraftStore.AFTER_DEFAULT;
    private long detailClipStartMs = 0, detailTrialEndMs = -1, detailAutoPauseAtMs = -1;
    private String detailFramesKey = "";
    private boolean detailTrialPlaying = false;

    // Sound page.
    private AudioSettings soundDraft;
    private double soundDuration = 0.0;
    private String soundPeaksPath = null;
    private float[] soundPeaks = new float[0];
    private String soundAuditionKey = null;
    private boolean soundEverAuditioned = false;
    private boolean soundTrialPlaying = false;
    private boolean photoAuditionPlaying = false;
    private long auditionEndAtMs = 0;
    private String pendingAudioMode = null;

    // Jobs.
    private Job job = null;
    private Exporter exporter;
    private WebpExporter webpExporter;
    private int jobSeq = 0;
    private int analyzeBasePercent = 0;
    private boolean analyzeRetrying = false;

    // Export request / result dialog.
    private ExportRequest lastExportRequest;
    private AlertDialog resultDialog;
    private TextView resultTitle, resultSub, resultDetail, resultNotes;
    private LimeProgress resultBar;
    private LinearLayout resultButtons;
    private long importPrevPage = PAGE_INTRO;
    private String importBaseName = "";

    private static final class Job {
        final int id;
        final String kind; // import | analyze | export
        final int oldPage;
        final AtomicBoolean cancel = new AtomicBoolean(false);
        long began;
        long lastUpdate;
        Thread thread;
        ExportRequest request;

        Job(int id, String kind, int oldPage) {
            this.id = id;
            this.kind = kind;
            this.oldPage = oldPage;
        }
    }

    private static final class ExportRequest {
        String format;
        boolean separate;
        AudioSettings audio;
        List<double[]> ranges;
        long[] coversMs;
        String stem;
    }

    private static final class ReviewRow {
        int index;
        LinearLayout row;
        View bar;
        HitCheckBox check;
        FrameLayout thumbBox;
        ImageView thumb;
        TextView thumbPlaceholder, time, kind;
    }

    private static final class FormatCard {
        LinearLayout root;
        GlyphView icon;
        TextView title, sub;
        GlyphView check;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        handler = new Handler(Looper.getMainLooper());
        hideUndo = () -> {
            undoIndex = -1;
            if (reviewUndoBar != null) reviewUndoBar.setVisibility(View.GONE);
        };
        thumbExecutor = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "hoopcut-thumbs"); t.setDaemon(true); return t; });
        setupWindow();
        buildPlayer();
        buildAuditionPlayer();
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        pageHost = new FrameLayout(this);
        pageHost.setBackgroundColor(BG);
        root.addView(pageHost, new LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        setContentView(root);
        buildAllPages();
        setPage(PAGE_INTRO);
    }

    private void setupWindow() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
    }

    @Override protected void onResume() {
        super.onResume();
        handler.removeCallbacks(mainTicker);
        handler.post(mainTicker);
        if (job != null) {
            handler.removeCallbacks(elapsedTicker);
            handler.post(elapsedTicker);
        }
    }

    @Override protected void onPause() {
        super.onPause();
        handler.removeCallbacks(mainTicker);
        handler.removeCallbacks(elapsedTicker);
        stopAllAuditions();
        if (player != null && !detailTrialPlaying) player.pause();
        saveDraft();
    }

    @Override protected void onStop() {
        super.onStop();
        stopAllAuditions();
        if (player != null) player.pause();
        saveDraft();
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        Job current = job;
        job = null;
        if (current != null) {
            current.cancel.set(true);
            Exporter running = exporter;
            exporter = null;
            if (running != null) running.cancel();
            WebpExporter runningWebp = webpExporter;
            webpExporter = null;
            if (runningWebp != null) runningWebp.cancel();
        }
        if (player != null) { player.release(); player = null; }
        if (auditionPlayer != null) { auditionPlayer.release(); auditionPlayer = null; }
        if (thumbExecutor != null) thumbExecutor.shutdownNow();
        if (resultDialog != null) { try { resultDialog.dismiss(); } catch (Exception ignored) {} }
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (handler == null) return;
        applyReviewLayout();
        if (currentPage == PAGE_DETAIL) refreshDetailUi();
        if (currentPage == PAGE_REVIEW) updateReviewUi();
    }

    @Override public void onBackPressed() {
        if (job != null) {
            if ("export".equals(job.kind) && resultDialog != null && resultDialog.isShowing()) return;
            requestCancelJob();
            return;
        }
        switch (currentPage) {
            case PAGE_INTRO:
                super.onBackPressed();
                return;
            case PAGE_PREPARE:
                saveDraft();
                setPage(PAGE_INTRO);
                return;
            case PAGE_ANALYZE:
                if (analyzeInterrupted.getVisibility() == View.VISIBLE) {
                    analyzeBackToDraft();
                } else {
                    setPage(hasDraftOrEvents() ? PAGE_REVIEW : PAGE_PREPARE);
                }
                return;
            case PAGE_REVIEW:
                if (twoPaneMode || lowLandscapeMode) {
                    setPage(PAGE_PREPARE);
                    refreshPrepareUi();
                } else {
                    setPage(PAGE_PREPARE);
                    refreshPrepareUi();
                }
                return;
            case PAGE_DETAIL:
                closeDetailDiscard();
                return;
            case PAGE_EXPORT:
                setPage(PAGE_REVIEW);
                refreshReviewRows();
                applyReviewLayout();
                updateReviewUi();
                return;
            case PAGE_SOUND:
                closeSoundDiscard();
                return;
            case PAGE_PHOTO:
                closePhotoBack();
                return;
            default:
                super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------ player

    private void buildPlayer() {
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build();
        player = new ExoPlayer.Builder(this).setAudioAttributes(attributes, true)
                .setHandleAudioBecomingNoisy(true).build();
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                updatePlayButtons();
                if (state == Player.STATE_ENDED) limitMs = null;
            }
            @Override public void onIsPlayingChanged(boolean isPlaying) {
                updatePlayButtons();
                if (isPlaying) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
            @Override public void onPlayerError(PlaybackException error) {
                Log.w(TAG, "playback error", error);
                if (!playerErrorShown) {
                    playerErrorShown = true;
                    if (audioPlayerErrorView != null) {
                        audioPlayerErrorView.setVisibility(View.VISIBLE);
                        audioPlayerErrorView.setText("画面预览失败，请尝试 H.264 MP4 格式。");
                    }
                    Toast.makeText(MainActivity.this, "画面预览失败，请尝试 H.264 MP4 格式。", Toast.LENGTH_LONG).show();
                }
                updatePlayButtons();
            }
        });
    }

    private void buildAuditionPlayer() {
        AudioAttributes attributes = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build();
        auditionPlayer = new ExoPlayer.Builder(this).setAudioAttributes(attributes, true).build();
    }

    private long durationMs() {
        return video != null ? video.durationMs() : 0L;
    }

    private void preparePlayerForVideo() {
        if (player == null || videoFile == null) return;
        playerErrorShown = false;
        if (audioPlayerErrorView != null) audioPlayerErrorView.setVisibility(View.GONE);
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)));
        player.setPlayWhenReady(false);
        player.prepare();
        if (auditionPlayer != null) {
            auditionPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)));
            auditionPlayer.setPlayWhenReady(false);
            auditionPlayer.prepare();
        }
    }

    private void updatePlayButtons() {
        if (reviewPlayGlyph != null) {
            boolean playing = player != null && player.isPlaying();
            reviewPlayGlyph.setGlyph(playing ? GlyphView.PAUSE : GlyphView.PLAY);
            if (reviewPlayBtn != null) reviewPlayBtn.setContentDescription(playing ? "暂停" : "播放");
        }
    }

    private void seekTo(long ms, boolean clearLimit) {
        if (player == null) return;
        ms = Math.max(0, Math.min(durationMs(), ms));
        if (clearLimit) limitMs = null;
        cursorMs = ms;
        player.seekTo(ms);
        if (reviewTimeline != null) reviewTimeline.setPosition(ms);
        if (reviewClock != null) reviewClock.setText(clockOf(ms) + " / " + clockOf(durationMs()));
    }

    private String clockOf(long ms) {
        return stampMs(Math.max(0, ms));
    }

    private final Runnable mainTicker = new Runnable() {
        @Override public void run() {
            if (player != null && hasVideo) {
                long pos = Math.max(0, player.getCurrentPosition());
                if (currentPage == PAGE_REVIEW) {
                    cursorMs = pos;
                    if (reviewTimeline != null) reviewTimeline.setPosition(pos);
                    if (reviewClock != null) reviewClock.setText(clockOf(pos) + " / " + clockOf(durationMs()));
                    if (limitMs != null && pos >= limitMs) {
                        limitMs = null;
                        player.pause();
                    }
                } else if (currentPage == PAGE_DETAIL) {
                    if (detailAutoPauseAtMs >= 0 && pos >= detailAutoPauseAtMs) {
                        detailAutoPauseAtMs = -1;
                        player.pause();
                    }
                    if (detailTrialPlaying && detailTrialEndMs >= 0 && pos >= detailTrialEndMs) {
                        detailTrialEndMs = -1;
                        detailTrialPlaying = false;
                        player.pause();
                    }
                }
                if (soundTrialPlaying || photoAuditionPlaying) {
                    if (System.currentTimeMillis() >= auditionEndAtMs) stopAllAuditions();
                }
            }
            handler.postDelayed(this, 100);
        }
    };

    private void playPauseReview() {
        if (!hasVideo || job != null || currentPage != PAGE_REVIEW) return;
        if (player.isPlaying()) {
            player.pause();
            return;
        }
        long pos = cursorMs;
        if (durationMs() > 0 && pos >= durationMs() - 80) {
            cursorMs = 0;
            player.seekTo(0);
            pos = 0;
        }
        limitMs = null;
        previewMode = null;
        previewIndex = -1;
        updateReviewBadge();
        player.play();
    }

    private void nudgeMs(long deltaMs) {
        if (!hasVideo || job != null || currentPage != PAGE_REVIEW) return;
        limitMs = null;
        previewMode = null;
        previewIndex = -1;
        seekTo(cursorMs + deltaMs, false);
        updateReviewBadge();
        updateReviewUi();
    }

    private void previewHit(int index, String mode) {
        if (job != null || !hasVideo || index < 0 || index >= events.size()) return;
        Hit hit = events.get(index);
        long t = Math.round(hit.time * 1000);
        long a, b;
        if ("full".equals(mode)) {
            a = Math.max(0, t - before * 1000L);
            b = Math.min(durationMs(), t + after * 1000L);
        } else {
            a = Math.max(0, t - PREVIEW_MS);
            b = Math.min(durationMs(), t + PREVIEW_MS);
        }
        selectedHit = index;
        previewIndex = index;
        previewMode = "full".equals(mode) ? "full" : "quick";
        player.pause();
        player.seekTo(a);
        limitMs = b;
        if (b > a + 20) player.play();
        updateReviewUi();
    }

    private static final long PREVIEW_MS = 2000L;

    // ------------------------------------------------------------------ small view helpers

    private TextView body(String s, float sp, int color, boolean bold) {
        return text(this, s, sp, color, bold);
    }

    private LinearLayout roundCard(int fill, int strokeColor, float radiusDp) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(fill, dp(this, radiusDp), dp(this, 1), strokeColor));
        return box;
    }

    private LinearLayout hrow(int left, int top, int right, int bottom, View... children) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(this, left), dp(this, top), dp(this, right), dp(this, bottom));
        for (View v : children) {
            if (v == null) row.addView(space(this));
            else row.addView(v);
        }
        return row;
    }

    private LinearLayout.LayoutParams wlp(int w, int h) {
        return new LinearLayout.LayoutParams(w == -1 ? MATCH_PARENT : w, h == -1 ? WRAP_CONTENT : h);
    }

    private int widthPx() {
        return getResources().getDisplayMetrics().widthPixels;
    }

    private int heightPx() {
        return getResources().getDisplayMetrics().heightPixels;
    }

    private FrameLayout clickableGlyph(int glyph, String description, int sizeDp, int color, View.OnClickListener click) {
        FrameLayout wrap = new FrameLayout(this);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(dp(this, sizeDp), dp(this, sizeDp)));
        wrap.setBackground(round(0, dp(this, 8), 0, 0));
        GlyphView g = new GlyphView(this, glyph, color, 20);
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(dp(this, 22), dp(this, 22));
        glp.gravity = Gravity.CENTER;
        wrap.addView(g, glp);
        wrap.setClickable(true);
        wrap.setFocusable(true);
        wrap.setContentDescription(description);
        wrap.setOnClickListener(click);
        return wrap;
    }

    private LinearLayout buildTopBar(String title, boolean back, boolean help) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(this, 8), 0, dp(this, 8), 0);
        bar.setBackgroundColor(BG);
        bar.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 52)));
        if (back) {
            FrameLayout backWrap = clickableGlyph(GlyphView.BACK, "返回", 48, TEXT, v -> onBackPressed());
            bar.addView(backWrap);
        } else {
            bar.addView(new View(this), new LinearLayout.LayoutParams(dp(this, 16), 1));
        }
        TextView t = body(title, 18, TEXT, true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        tp.leftMargin = dp(this, 6);
        bar.addView(t, tp);
        if (help) {
            Button h = button(this, "帮助", Ui.STYLE_PLAIN);
            h.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 56), dp(this, 48)));
            h.setOnClickListener(v -> showHelp());
            bar.addView(h);
        }
        return bar;
    }

    private LinearLayout brandRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        BallMarkView mark = new BallMarkView(this);
        row.addView(mark, new LinearLayout.LayoutParams(dp(this, 28), dp(this, 28)));
        TextView name = body("篮刻", 19, TEXT, true);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        np.leftMargin = dp(this, 7);
        row.addView(name, np);
        TextView tag = body("HOOPCUT", 10, DIM, true);
        tag.setLetterSpacing(0.14f);
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        gp.leftMargin = dp(this, 7);
        gp.topMargin = dp(this, 3);
        row.addView(tag, gp);
        return row;
    }

    private LinearLayout pageRoot() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(BG);
        page.setLayoutParams(new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        return page;
    }

    private LinearLayout bottomBar(View... children) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(dp(this, 16), dp(this, 8), dp(this, 16), dp(this, 10));
        bar.setBackgroundColor(BG);
        for (View v : children) bar.addView(v);
        return bar;
    }

    // ------------------------------------------------------------------ page construction

    private void buildAllPages() {
        pages[PAGE_INTRO] = buildIntroPage();
        pages[PAGE_PREPARE] = buildPreparePage();
        pages[PAGE_ANALYZE] = buildAnalyzePage();
        pages[PAGE_REVIEW] = buildReviewPage();
        pages[PAGE_DETAIL] = buildDetailPage();
        pages[PAGE_EXPORT] = buildExportPage();
        pages[PAGE_SOUND] = buildSoundPage();
        pages[PAGE_PHOTO] = buildPhotoPage();
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] == null) continue;
            pages[i].setVisibility(View.GONE);
            pageHost.addView(pages[i]);
        }
    }

    // ---- Intro

    private CourtView introCourt;
    private Button introChooseBtn;

    private View buildIntroPage() {
        LinearLayout page = pageRoot();
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(this, 16), 0, dp(this, 8), 0);
        top.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 56)));
        top.addView(brandRow());
        top.addView(space(this));
        Button help = button(this, "帮助", Ui.STYLE_PLAIN);
        help.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 56), dp(this, 48)));
        help.setOnClickListener(v -> showHelp());
        top.addView(help);
        page.addView(top);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(this, 16), dp(this, 8), dp(this, 16), dp(this, 12));
        scroll.addView(content, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        introCourt = new CourtView(this);
        content.addView(introCourt, new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 250)));
        TextView title = body("从一段篮球录像开始", 22, TEXT, true);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        tp.topMargin = dp(this, 14);
        content.addView(title, tp);
        TextView sub = body("找出可能的进球，再由你挑选。\n视频只在手机上处理。", 14, DIM, false);
        sub.setGravity(Gravity.CENTER);
        sub.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        sp.topMargin = dp(this, 8);
        content.addView(sub, sp);
        content.addView(new View(this), new LinearLayout.LayoutParams(1, dp(this, 64), 1f));
        introChooseBtn = button(this, "＋ 选择视频", Ui.STYLE_PRIMARY);
        introChooseBtn.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 52)));
        introChooseBtn.setOnClickListener(v -> chooseVideo());
        content.addView(introChooseBtn);
        TextView again = body("再次选择同一视频可继续复核", 12, DIM, false);
        again.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        ap.topMargin = dp(this, 12);
        content.addView(again, ap);
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));
        return page;
    }

    // ---- Prepare

    private ImageView preparePreview;
    private TextView preparePreviewBadge, preparePreviewNote, prepareName, prepareMeta;
    private Button prepareChangeBtn, prepareStartBtn, prepareContinueBtn, prepareRestartBtn;
    private LinearLayout prepareModeRow;
    private final Button[] prepareModeButtons = new Button[3];
    private LinearLayout prepareDurationRow;
    private TextView prepareDurationValue, prepareDraftBody;
    private LinearLayout prepareDraftCard, prepareBottomRow;

    private View buildPreparePage() {
        LinearLayout page = pageRoot();
        page.addView(buildTopBar("准备识别", true, true));
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(this, 16), dp(this, 4), dp(this, 16), dp(this, 16));
        scroll.addView(content, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        FrameLayout previewWrap = new FrameLayout(this);
        previewWrap.setBackground(round(0xFF080B0D, dp(this, 12), dp(this, 1), LINE));
        previewWrap.setClipToOutline(true);
        preparePreview = new ImageView(this);
        preparePreview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        FrameLayout.LayoutParams ivlp = new FrameLayout.LayoutParams(MATCH_PARENT, dp(this, 196));
        previewWrap.addView(preparePreview, ivlp);
        preparePreviewNote = body("正在读取首帧…", 13, DIM, false);
        preparePreviewNote.setGravity(Gravity.CENTER);
        previewWrap.addView(preparePreviewNote, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        preparePreviewBadge = body("", 12, TEXT, true);
        preparePreviewBadge.setBackground(round(0xE60C1011, dp(this, 7), 0, 0));
        preparePreviewBadge.setPadding(dp(this, 9), dp(this, 4), dp(this, 9), dp(this, 4));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        blp.gravity = Gravity.TOP | Gravity.START;
        blp.setMargins(dp(this, 10), dp(this, 10), 0, 0);
        previewWrap.addView(preparePreviewBadge, blp);
        content.addView(previewWrap, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams nrp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        nrp.topMargin = dp(this, 12);
        prepareName = body("", 18, TEXT, true);
        nameRow.addView(prepareName, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        prepareChangeBtn = button(this, "更换", Ui.STYLE_PLAIN);
        prepareChangeBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 64), dp(this, 48)));
        prepareChangeBtn.setOnClickListener(v -> chooseVideo());
        nameRow.addView(prepareChangeBtn);
        content.addView(nameRow, nrp);
        prepareMeta = body("", 13, DIM, false);
        content.addView(prepareMeta, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        audioPlayerErrorView = body("", 12, Ui.AMBER, false);
        audioPlayerErrorView.setVisibility(View.GONE);
        content.addView(audioPlayerErrorView, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        content.addView(Ui.divider(this), new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 1)));

        TextView modeCap = body("拍摄机位", 14, TEXT, true);
        modeCap.setPadding(0, dp(this, 10), 0, dp(this, 6));
        content.addView(modeCap);
        prepareModeRow = new LinearLayout(this);
        prepareModeRow.setOrientation(LinearLayout.HORIZONTAL);
        prepareModeRow.setBackground(round(0xFF1E2628, dp(this, 10), dp(this, 1), LINE));
        prepareModeRow.setPadding(dp(this, 3), dp(this, 3), dp(this, 3), dp(this, 3));
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            Button b = button(this, MODE_LABELS[i], Ui.STYLE_DEFAULT);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            b.setContentDescription(MODE_LABELS[i] + "识别，" + MODE_HELP[i]);
            b.setOnClickListener(v -> {
                if (job != null) return;
                modeIndex = idx;
                saveDraft();
                refreshPrepareUi();
            });
            prepareModeButtons[i] = b;
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(this, 44), 1f);
            bp.setMargins(dp(this, 2), 0, dp(this, 2), 0);
            prepareModeRow.addView(b, bp);
        }
        content.addView(prepareModeRow, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        TextView modeHelp = body("不确定时用自动。跟拍识别仍在实验中。", 12, DIM, false);
        modeHelp.setPadding(0, dp(this, 6), 0, 0);
        content.addView(modeHelp);
        content.addView(Ui.divider(this), new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 1)));

        prepareDurationRow = new LinearLayout(this);
        prepareDurationRow.setOrientation(LinearLayout.HORIZONTAL);
        prepareDurationRow.setGravity(Gravity.CENTER_VERTICAL);
        prepareDurationRow.setClickable(true);
        prepareDurationRow.setFocusable(true);
        prepareDurationRow.setMinimumHeight(dp(this, 56));
        prepareDurationRow.setContentDescription("片段时长，点击调整");
        prepareDurationRow.setOnClickListener(v -> openDetail(-1));
        prepareDurationRow.addView(body("片段时长", 15, TEXT, true));
        prepareDurationRow.addView(space(this));
        prepareDurationValue = body("前 6 秒 / 后 3 秒 ›", 14, DIM, false);
        prepareDurationRow.addView(prepareDurationValue);
        content.addView(prepareDurationRow, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        TextView durHelp = body("识别后也可以改，不用重扫。", 12, DIM, false);
        content.addView(durHelp);
        content.addView(new View(this), new LinearLayout.LayoutParams(1, dp(this, 10)));

        prepareDraftCard = roundCard(PANEL_2, LINE, 12);
        prepareDraftCard.setPadding(dp(this, 14), dp(this, 12), dp(this, 14), dp(this, 12));
        prepareDraftCard.addView(body("发现上次复核草稿", 15, TEXT, true));
        prepareDraftBody = body("", 13, DIM, false);
        prepareDraftBody.setLineSpacing(0, 1.25f);
        prepareDraftCard.addView(prepareDraftBody);
        content.addView(prepareDraftCard, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        LinearLayout bottom = bottomBar();
        prepareBottomRow = new LinearLayout(this);
        prepareBottomRow.setOrientation(LinearLayout.HORIZONTAL);
        prepareBottomRow.setGravity(Gravity.CENTER_VERTICAL);
        prepareRestartBtn = button(this, "重新识别", Ui.STYLE_GHOST);
        prepareRestartBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 50), 0.42f));
        prepareRestartBtn.setOnClickListener(v -> analyze());
        prepareContinueBtn = button(this, "继续复核", Ui.STYLE_PRIMARY);
        prepareContinueBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 50), 1f));
        prepareContinueBtn.setOnClickListener(v -> enterReview());
        prepareStartBtn = button(this, "开始识别", Ui.STYLE_PRIMARY);
        prepareStartBtn.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 50)));
        prepareStartBtn.setOnClickListener(v -> analyze());
        bottom.addView(prepareBottomRow);
        page.addView(bottom);
        return page;
    }

    private TextView audioPlayerErrorView;

    // ---- Analyze / import status

    private TextView analyzeBarTitle, analyzeStepLabel, analyzeStageTitle, analyzePercent, analyzeElapsed,
            analyzeStep1, analyzeStep2, analyzeStaleNote, analyzeRetryNote, analyzeEstimate,
            analyzeFileName, analyzeFileMeta;
    private TextView analyzeFilePlaceholder;
    private ImageView analyzeFileThumb;
    private LimeProgress analyzeBar;
    private LinearLayout analyzeRunning, analyzeInterrupted, analyzeBottomBar, analyzeForegroundCard, analyzeStepsBox;
    private Button analyzeCancelBtn, analyzeBackDraftBtn, analyzeRestartBtn;

    private View buildAnalyzePage() {
        LinearLayout page = pageRoot();
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(this, 8), 0, dp(this, 8), 0);
        top.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 52)));
        top.addView(clickableGlyph(GlyphView.BACK, "返回", 48, TEXT, v -> onBackPressed()));
        analyzeBarTitle = body("识别进球", 18, TEXT, true);
        top.addView(analyzeBarTitle, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        Button help = button(this, "帮助", Ui.STYLE_PLAIN);
        help.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 56), dp(this, 48)));
        help.setOnClickListener(v -> showHelp());
        top.addView(help);
        page.addView(top);

        FrameLayout host = new FrameLayout(this);
        page.addView(host, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        ScrollView scroll = new ScrollView(this);
        analyzeRunning = new LinearLayout(this);
        analyzeRunning.setOrientation(LinearLayout.VERTICAL);
        analyzeRunning.setPadding(dp(this, 16), dp(this, 4), dp(this, 16), dp(this, 16));
        scroll.addView(analyzeRunning, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        host.addView(scroll, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        LinearLayout fileCard = new LinearLayout(this);
        fileCard.setOrientation(LinearLayout.HORIZONTAL);
        fileCard.setGravity(Gravity.CENTER_VERTICAL);
        fileCard.setBackground(round(PANEL_2, dp(this, 12), dp(this, 1), LINE));
        fileCard.setPadding(dp(this, 10), dp(this, 10), dp(this, 12), dp(this, 10));
        FrameLayout thumbBox = new FrameLayout(this);
        thumbBox.setBackground(round(0xFF1D2528, dp(this, 8), 0, 0));
        analyzeFileThumb = new ImageView(this);
        analyzeFileThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbBox.addView(analyzeFileThumb, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        analyzeFilePlaceholder = body("", 10, DIM, false);
        analyzeFilePlaceholder.setGravity(Gravity.CENTER);
        thumbBox.addView(analyzeFilePlaceholder, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        LinearLayout.LayoutParams tbp = new LinearLayout.LayoutParams(dp(this, 82), dp(this, 48));
        tbp.rightMargin = dp(this, 10);
        fileCard.addView(thumbBox, tbp);
        LinearLayout fileTexts = new LinearLayout(this);
        fileTexts.setOrientation(LinearLayout.VERTICAL);
        analyzeFileName = body("", 14, TEXT, true);
        analyzeFileName.setSingleLine(true);
        analyzeFileName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        analyzeFileMeta = body("", 12, DIM, false);
        fileTexts.addView(analyzeFileName);
        fileTexts.addView(analyzeFileMeta);
        fileCard.addView(fileTexts, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        analyzeRunning.addView(fileCard, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout stageRow = new LinearLayout(this);
        stageRow.setOrientation(LinearLayout.HORIZONTAL);
        stageRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        srp.topMargin = dp(this, 22);
        analyzeStageTitle = body("正在寻找投篮", 20, TEXT, true);
        stageRow.addView(analyzeStageTitle, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        analyzeStepLabel = body("第 1 步 / 共 2 步", 13, DIM, false);
        stageRow.addView(analyzeStepLabel);
        analyzeRunning.addView(stageRow, srp);
        analyzePercent = body("0%", 46, TEXT, true);
        analyzeRunning.addView(analyzePercent);
        analyzeBar = new LimeProgress(this);
        analyzeRunning.addView(analyzeBar, new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 8)));
        LinearLayout progRow = new LinearLayout(this);
        progRow.setOrientation(LinearLayout.HORIZONTAL);
        progRow.setPadding(0, dp(this, 6), 0, 0);
        progRow.addView(body("总进度", 12, DIM, false));
        progRow.addView(space(this));
        analyzeElapsed = body("已用 00:00", 12, DIM, false);
        analyzeElapsed.setTypeface(Typeface.MONOSPACE);
        progRow.addView(analyzeElapsed);
        analyzeRunning.addView(progRow);
        analyzeEstimate = body("", 12, DIM, false);
        analyzeEstimate.setPadding(0, dp(this, 2), 0, 0);
        analyzeRunning.addView(analyzeEstimate);
        analyzeRunning.addView(Ui.divider(this), new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 1)));
        analyzeStepsBox = new LinearLayout(this);
        analyzeStepsBox.setOrientation(LinearLayout.VERTICAL);
        analyzeStepsBox.setPadding(0, dp(this, 12), 0, 0);
        analyzeStep1 = body("◷  正在寻找可能的投篮", 16, TEXT, true);
        analyzeStep2 = body("○  正在核对投篮", 16, DIM, true);
        analyzeStepsBox.addView(analyzeStep1);
        LinearLayout.LayoutParams s2p = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        s2p.topMargin = dp(this, 10);
        analyzeStepsBox.addView(analyzeStep2, s2p);
        analyzeRunning.addView(analyzeStepsBox);
        analyzeRetryNote = body("正在换一种方式重试，进度将重新计算。", 12, Ui.AMBER, false);
        analyzeRetryNote.setVisibility(View.GONE);
        LinearLayout.LayoutParams rnp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        rnp.topMargin = dp(this, 8);
        analyzeRunning.addView(analyzeRetryNote, rnp);
        analyzeStaleNote = body("", 12, Ui.AMBER, false);
        analyzeStaleNote.setVisibility(View.GONE);
        LinearLayout.LayoutParams snp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        snp.topMargin = dp(this, 6);
        analyzeRunning.addView(analyzeStaleNote, snp);
        TextView compHint = body("先按固定时间网格寻找可能的投篮，再回到原视频核对球有没有穿过篮筐。两步共用一条总进度，切阶段不归零。", 12, DIM, false);
        compHint.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams chp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        chp.topMargin = dp(this, 10);
        analyzeRunning.addView(compHint, chp);

        analyzeForegroundCard = roundCard(PANEL_2, LINE, 12);
        analyzeForegroundCard.setPadding(dp(this, 14), dp(this, 12), dp(this, 14), dp(this, 12));
        analyzeForegroundCard.addView(body("请保持应用在前台", 14, TEXT, true));
        TextView fgBody = body("锁屏或切换应用可能中断识别。长视频建议接通电源。", 12, DIM, false);
        fgBody.setLineSpacing(0, 1.25f);
        analyzeForegroundCard.addView(fgBody);
        LinearLayout.LayoutParams fcp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        fcp.topMargin = dp(this, 16);
        analyzeRunning.addView(analyzeForegroundCard, fcp);

        analyzeInterrupted = new LinearLayout(this);
        analyzeInterrupted.setOrientation(LinearLayout.VERTICAL);
        analyzeInterrupted.setPadding(dp(this, 24), dp(this, 24), dp(this, 24), dp(this, 24));
        analyzeInterrupted.setGravity(Gravity.CENTER_VERTICAL);
        analyzeInterrupted.setVisibility(View.GONE);
        analyzeInterrupted.addView(body("识别中断，草稿还在", 22, TEXT, true));
        TextView intBody = body("上次分析没有完成。重新开始会从头识别；已保存的复核记录仍可打开。", 14, DIM, false);
        intBody.setLineSpacing(0, 1.3f);
        LinearLayout.LayoutParams ibp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        ibp.topMargin = dp(this, 8);
        analyzeInterrupted.addView(intBody, ibp);
        LinearLayout intBtns = new LinearLayout(this);
        intBtns.setOrientation(LinearLayout.HORIZONTAL);
        intBtns.setPadding(0, dp(this, 16), 0, 0);
        analyzeBackDraftBtn = button(this, "返回草稿", Ui.STYLE_GHOST);
        analyzeBackDraftBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 48), 1f));
        analyzeBackDraftBtn.setOnClickListener(v -> analyzeBackToDraft());
        analyzeRestartBtn = button(this, "重新开始", Ui.STYLE_PRIMARY);
        analyzeRestartBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 48), 1f));
        analyzeRestartBtn.setOnClickListener(v -> analyze());
        intBtns.addView(analyzeBackDraftBtn);
        LinearLayout.LayoutParams rbp = new LinearLayout.LayoutParams(0, dp(this, 48), 1f);
        rbp.leftMargin = dp(this, 10);
        intBtns.addView(analyzeRestartBtn, rbp);
        analyzeInterrupted.addView(intBtns, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        host.addView(analyzeInterrupted, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));

        analyzeBottomBar = bottomBar();
        analyzeCancelBtn = button(this, "取消识别", Ui.STYLE_GHOST);
        analyzeCancelBtn.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 48)));
        analyzeCancelBtn.setOnClickListener(v -> requestCancelJob());
        analyzeBottomBar.addView(analyzeCancelBtn);
        page.addView(analyzeBottomBar);
        return page;
    }

    // ---- Review

    private LinearLayout reviewContent, reviewPlayerSection, reviewListSection, reviewControls, reviewTrimRow,
            reviewFilterRow, reviewListContainer, reviewUndoBar;
    private FrameLayout reviewVideoWrap;
    private AspectBox reviewAspectBox;
    private TextureView reviewTexture;
    private TextView reviewBadge, reviewClock, reviewUndoText, reviewDraftBtn, reviewDraftLabel;
    private TimelineView reviewTimeline;
    private FrameLayout reviewPlayBtn;
    private GlyphView reviewPlayGlyph;
    private Button reviewMarkBtn, reviewTrimBtn, reviewSeeFullBtn, reviewFilterAllBtn, reviewFilterPendingBtn,
            reviewSelectBtn, reviewUndoBtn, exportSettingsBtn, landListToggle, reviewFullscreenBtn;
    private ScrollView reviewListScroll;
    private final List<ReviewRow> reviewRows = new ArrayList<>();
    private final Map<Integer, ReviewRow> reviewRowsByIndex = new HashMap<>();

    private View buildReviewPage() {
        LinearLayout page = pageRoot();
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(this, 8), 0, dp(this, 4), 0);
        top.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 52)));
        top.addView(clickableGlyph(GlyphView.BACK, "返回设置", 48, TEXT, v -> onBackPressed()));
        top.addView(body("进球复核", 18, TEXT, true), new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        top.addView(space(this));
        reviewDraftBtn = button(this, "草稿已保存", Ui.STYLE_PLAIN);
        reviewDraftBtn.setLayoutParams(new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 40)));
        reviewDraftBtn.setOnClickListener(v -> retrySaveDraft());
        top.addView(reviewDraftBtn);
        Button more = button(this, "⋯", Ui.STYLE_PLAIN);
        more.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 40), dp(this, 48)));
        more.setContentDescription("更多");
        more.setOnClickListener(this::showReviewMenu);
        top.addView(more);
        page.addView(top);

        reviewContent = new LinearLayout(this);
        reviewContent.setOrientation(LinearLayout.VERTICAL);
        page.addView(reviewContent, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        reviewPlayerSection = new LinearLayout(this);
        reviewPlayerSection.setOrientation(LinearLayout.VERTICAL);
        reviewPlayerSection.setPadding(dp(this, 12), dp(this, 2), dp(this, 12), 0);
        reviewVideoWrap = new FrameLayout(this);
        reviewVideoWrap.setBackground(round(0xFF06090A, dp(this, 12), dp(this, 1), 0xFF1C2528));
        reviewVideoWrap.setClipToOutline(true);
        reviewAspectBox = new AspectBox(this);
        reviewTexture = new TextureView(this);
        reviewAspectBox.addView(reviewTexture, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        reviewVideoWrap.addView(reviewAspectBox, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        reviewBadge = body("原片", 12, TEXT, true);
        reviewBadge.setBackground(round(0xE60C1011, dp(this, 7), 0, 0));
        reviewBadge.setPadding(dp(this, 9), dp(this, 4), dp(this, 9), dp(this, 4));
        FrameLayout.LayoutParams rblp = new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        rblp.gravity = Gravity.TOP | Gravity.START;
        rblp.setMargins(dp(this, 10), dp(this, 10), 0, 0);
        reviewVideoWrap.addView(reviewBadge, rblp);
        reviewPlayerSection.addView(reviewVideoWrap, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        reviewTimeline = new TimelineView(this);
        reviewTimeline.setOnSeek(ms -> {
            if (job != null) return;
            limitMs = null;
            previewMode = null;
            previewIndex = -1;
            seekTo(ms, true);
            updateReviewBadge();
            updateReviewUi();
        });
        reviewPlayerSection.addView(reviewTimeline, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        reviewControls = new LinearLayout(this);
        reviewControls.setOrientation(LinearLayout.HORIZONTAL);
        reviewControls.setGravity(Gravity.CENTER_VERTICAL);
        reviewPlayBtn = new FrameLayout(this);
        reviewPlayBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 44), dp(this, 44)));
        reviewPlayBtn.setClickable(true);
        reviewPlayBtn.setFocusable(true);
        reviewPlayBtn.setContentDescription("播放");
        reviewPlayGlyph = new GlyphView(this, GlyphView.PLAY, TEXT, 20);
        FrameLayout.LayoutParams pglp = new FrameLayout.LayoutParams(dp(this, 24), dp(this, 24));
        pglp.gravity = Gravity.CENTER;
        reviewPlayBtn.addView(reviewPlayGlyph, pglp);
        reviewPlayBtn.setOnClickListener(v -> playPauseReview());
        reviewControls.addView(reviewPlayBtn);
        reviewClock = body("00:00 / 00:00", 14, TEXT, true);
        reviewClock.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams ckp = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        ckp.leftMargin = dp(this, 8);
        reviewControls.addView(reviewClock, ckp);
        landListToggle = button(this, "列表", Ui.STYLE_PLAIN);
        landListToggle.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 52), dp(this, 44)));
        landListToggle.setVisibility(View.GONE);
        landListToggle.setOnClickListener(v -> {
            listExpanded = !listExpanded;
            applyReviewLayout();
        });
        reviewControls.addView(landListToggle);
        reviewMarkBtn = button(this, "＋ 补记", Ui.STYLE_GHOST);
        reviewMarkBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 78), dp(this, 42)));
        reviewMarkBtn.setOnClickListener(v -> markHitByUser());
        reviewControls.addView(reviewMarkBtn);
        reviewFullscreenBtn = button(this, "全屏", Ui.STYLE_PLAIN);
        reviewFullscreenBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 52), dp(this, 44)));
        reviewFullscreenBtn.setOnClickListener(v -> openFullscreenPreview());
        reviewControls.addView(reviewFullscreenBtn);
        reviewPlayerSection.addView(reviewControls, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        reviewTrimRow = new LinearLayout(this);
        reviewTrimRow.setOrientation(LinearLayout.HORIZONTAL);
        reviewTrimRow.setGravity(Gravity.CENTER_VERTICAL);
        reviewTrimBtn = button(this, "前 6 秒 / 后 3 秒 ⌄", Ui.STYLE_PLAIN);
        reviewTrimBtn.setContentDescription("片段时长，点击调整");
        reviewTrimBtn.setOnClickListener(v -> {
            if (job != null) return;
            int idx = selectedHit;
            if (idx < 0 || idx >= events.size()) idx = events.isEmpty() ? -1 : 0;
            openDetail(idx);
        });
        reviewTrimRow.addView(reviewTrimBtn, new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 44)));
        reviewTrimRow.addView(space(this));
        reviewSeeFullBtn = button(this, "▶ 看完整片段", Ui.STYLE_PLAIN);
        reviewSeeFullBtn.setOnClickListener(v -> {
            if (selectedHit < 0 || selectedHit >= events.size()) {
                if (!events.isEmpty()) selectedHit = 0; else return;
            }
            if ("full".equals(previewMode) && previewIndex == selectedHit) previewHit(selectedHit, "quick");
            else previewHit(selectedHit, "full");
        });
        reviewTrimRow.addView(reviewSeeFullBtn, new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 44)));
        reviewPlayerSection.addView(reviewTrimRow, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        reviewListSection = new LinearLayout(this);
        reviewListSection.setOrientation(LinearLayout.VERTICAL);
        reviewListSection.setPadding(dp(this, 16), dp(this, 4), dp(this, 16), dp(this, 6));
        reviewFilterRow = new LinearLayout(this);
        reviewFilterRow.setOrientation(LinearLayout.HORIZONTAL);
        reviewFilterRow.setGravity(Gravity.CENTER_VERTICAL);
        reviewFilterAllBtn = Ui.chip(this, "全部 0", true);
        reviewFilterAllBtn.setContentDescription("筛选：全部");
        reviewFilterAllBtn.setOnClickListener(v -> {
            filterMode = 0;
            rebuildReviewRows();
            updateReviewUi();
        });
        reviewFilterPendingBtn = Ui.chip(this, "需核对 0", false);
        reviewFilterPendingBtn.setContentDescription("筛选：需核对");
        reviewFilterPendingBtn.setOnClickListener(v -> {
            filterMode = 1;
            rebuildReviewRows();
            updateReviewUi();
        });
        reviewFilterRow.addView(reviewFilterAllBtn);
        LinearLayout.LayoutParams fpl = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        fpl.leftMargin = dp(this, 8);
        reviewFilterRow.addView(reviewFilterPendingBtn, fpl);
        reviewFilterRow.addView(space(this));
        reviewSelectBtn = button(this, "全选", Ui.STYLE_PLAIN);
        reviewSelectBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 78), dp(this, 44)));
        reviewSelectBtn.setOnClickListener(v -> selectAllAction());
        reviewFilterRow.addView(reviewSelectBtn);
        reviewListSection.addView(reviewFilterRow, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        reviewListScroll = new ScrollView(this);
        reviewListScroll.setFillViewport(true);
        reviewListContainer = new LinearLayout(this);
        reviewListContainer.setOrientation(LinearLayout.VERTICAL);
        reviewListContainer.setPadding(0, dp(this, 6), 0, dp(this, 6));
        reviewListScroll.addView(reviewListContainer, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        reviewListSection.addView(reviewListScroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        reviewUndoBar = new LinearLayout(this);
        reviewUndoBar.setOrientation(LinearLayout.HORIZONTAL);
        reviewUndoBar.setGravity(Gravity.CENTER_VERTICAL);
        reviewUndoBar.setBackground(round(0xFF26302F, dp(this, 10), dp(this, 1), 0xFF44554E));
        reviewUndoBar.setPadding(dp(this, 12), dp(this, 4), dp(this, 8), dp(this, 4));
        reviewUndoText = body("", 13, TEXT, false);
        reviewUndoBar.addView(reviewUndoText, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        reviewUndoBtn = button(this, "撤销", Ui.STYLE_PLAIN);
        reviewUndoBtn.setTextColor(LIME);
        reviewUndoBtn.setOnClickListener(v -> undoLastExclude());
        reviewUndoBar.addView(reviewUndoBtn, new LinearLayout.LayoutParams(dp(this, 60), dp(this, 42)));
        reviewUndoBar.setVisibility(View.GONE);
        reviewListSection.addView(reviewUndoBar, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        exportSettingsBtn = button(this, "导出设置 · 已选 0 / 0", Ui.STYLE_PRIMARY);
        exportSettingsBtn.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 50)));
        exportSettingsBtn.setOnClickListener(v -> openExportPage());
        reviewListSection.addView(exportSettingsBtn, new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 50)));

        applyReviewLayout();
        return page;
    }

    private void applyReviewLayout() {
        if (reviewContent == null) return;
        Configuration cfg = getResources().getConfiguration();
        boolean landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE;
        twoPaneMode = landscape && cfg.screenWidthDp >= 720 && cfg.screenHeightDp >= 420;
        lowLandscapeMode = landscape && cfg.screenWidthDp >= 720 && cfg.screenHeightDp < 420;
        if (!landscape) { twoPaneMode = false; lowLandscapeMode = false; listExpanded = false; }
        reviewContent.removeAllViews();
        if (reviewPlayerSection.getParent() != null) ((ViewGroup) reviewPlayerSection.getParent()).removeView(reviewPlayerSection);
        if (reviewListSection.getParent() != null) ((ViewGroup) reviewListSection.getParent()).removeView(reviewListSection);
        boolean horizontal = twoPaneMode || (lowLandscapeMode && listExpanded);
        reviewContent.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        landListToggle.setVisibility(lowLandscapeMode ? View.VISIBLE : View.GONE);
        if (lowLandscapeMode) landListToggle.setText(listExpanded ? "收起" : "列表");
        if (horizontal) {
            LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1.25f);
            LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(0, MATCH_PARENT, 1f);
            reviewPlayerSection.setPadding(dp(this, 10), dp(this, 4), dp(this, 4), dp(this, 6));
            reviewListSection.setPadding(dp(this, 4), dp(this, 4), dp(this, 12), dp(this, 6));
            reviewContent.addView(reviewPlayerSection, pl);
            reviewContent.addView(reviewListSection, ll);
            LinearLayout.LayoutParams wl = (LinearLayout.LayoutParams) reviewVideoWrap.getLayoutParams();
            wl.width = MATCH_PARENT; wl.height = 0; wl.weight = 1f;
            reviewVideoWrap.setLayoutParams(wl);
            FrameLayout.LayoutParams ab = (FrameLayout.LayoutParams) reviewAspectBox.getLayoutParams();
            ab.width = MATCH_PARENT; ab.height = MATCH_PARENT;
            reviewAspectBox.setLayoutParams(ab);
            reviewAspectBox.setMaxHeight(0);
        } else {
            reviewPlayerSection.setPadding(dp(this, 12), dp(this, 2), dp(this, 12), 0);
            reviewListSection.setPadding(dp(this, 16), dp(this, 4), dp(this, 16), dp(this, 6));
            reviewContent.addView(reviewPlayerSection, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            reviewContent.addView(reviewListSection, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));
            LinearLayout.LayoutParams wl = (LinearLayout.LayoutParams) reviewVideoWrap.getLayoutParams();
            wl.width = MATCH_PARENT; wl.height = WRAP_CONTENT; wl.weight = 0f;
            reviewVideoWrap.setLayoutParams(wl);
            FrameLayout.LayoutParams ab = (FrameLayout.LayoutParams) reviewAspectBox.getLayoutParams();
            ab.width = MATCH_PARENT; ab.height = WRAP_CONTENT;
            reviewAspectBox.setLayoutParams(ab);
            int maxH = Math.min(Math.round(heightPx() * 0.40f), dp(this, 330));
            reviewAspectBox.setMaxHeight(maxH);
        }
        if (lowLandscapeMode && !listExpanded) {
            // list section was added above as two-pane; rebuild so only the player is visible full width.
            reviewContent.removeAllViews();
            reviewContent.setOrientation(LinearLayout.VERTICAL);
            reviewPlayerSection.setPadding(dp(this, 10), dp(this, 4), dp(this, 10), dp(this, 6));
            reviewContent.addView(reviewPlayerSection, new LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
            LinearLayout.LayoutParams wl = (LinearLayout.LayoutParams) reviewVideoWrap.getLayoutParams();
            wl.width = MATCH_PARENT; wl.height = 0; wl.weight = 1f;
            reviewVideoWrap.setLayoutParams(wl);
            FrameLayout.LayoutParams ab = (FrameLayout.LayoutParams) reviewAspectBox.getLayoutParams();
            ab.width = MATCH_PARENT; ab.height = MATCH_PARENT;
            reviewAspectBox.setLayoutParams(ab);
            reviewAspectBox.setMaxHeight(0);
        }
    }

    // ---- Detail page

    private FrameLayout detailPreviewWrap;
    private AspectBox detailAspectBox;
    private TextureView detailTexture;
    private TextView detailBadge, detailStartLbl, detailHitLbl, detailEndLbl, detailBeforeValue, detailAfterValue;
    private Button detailBeforeMinus, detailBeforePlus, detailAfterMinus, detailAfterPlus, detailTrialBtn,
            detailApplyBtn;
    private TextView detailHelpSub;
    private HorizontalScrollView detailFramesScroll;
    private LinearLayout detailFramesRow;
    private LinearLayout detailTimeRow;

    private View buildDetailPage() {
        LinearLayout page = pageRoot();
        page.addView(buildTopBar("片段时长", true, true));
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(this, 16), dp(this, 4), dp(this, 16), dp(this, 16));
        scroll.addView(content, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        detailPreviewWrap = new FrameLayout(this);
        detailPreviewWrap.setBackground(round(0xFF06090A, dp(this, 12), dp(this, 1), 0xFF1C2528));
        detailPreviewWrap.setClipToOutline(true);
        detailAspectBox = new AspectBox(this);
        detailTexture = new TextureView(this);
        detailAspectBox.addView(detailTexture, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        detailPreviewWrap.addView(detailAspectBox, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        detailBadge = body("完整片段", 12, TEXT, true);
        detailBadge.setBackground(round(0xE60C1011, dp(this, 7), 0, 0));
        detailBadge.setPadding(dp(this, 9), dp(this, 4), dp(this, 9), dp(this, 4));
        FrameLayout.LayoutParams dblp = new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        dblp.gravity = Gravity.TOP | Gravity.START;
        dblp.setMargins(dp(this, 10), dp(this, 10), 0, 0);
        detailPreviewWrap.addView(detailBadge, dblp);
        content.addView(detailPreviewWrap, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        detailTimeRow = new LinearLayout(this);
        detailTimeRow.setOrientation(LinearLayout.HORIZONTAL);
        detailTimeRow.setGravity(Gravity.CENTER_VERTICAL);
        detailTimeRow.setPadding(dp(this, 10), dp(this, 8), dp(this, 10), dp(this, 4));
        detailStartLbl = body("", 13, TEXT, true);
        detailStartLbl.setTypeface(Typeface.MONOSPACE);
        detailHitLbl = body("", 14, LIME, true);
        detailHitLbl.setGravity(Gravity.CENTER);
        detailEndLbl = body("", 13, TEXT, true);
        detailEndLbl.setTypeface(Typeface.MONOSPACE);
        detailTimeRow.addView(detailStartLbl, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        detailTimeRow.addView(detailHitLbl, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        detailTimeRow.addView(detailEndLbl, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        ((LinearLayout.LayoutParams) detailEndLbl.getLayoutParams()).gravity = Gravity.END;
        content.addView(detailTimeRow);

        detailFramesScroll = new HorizontalScrollView(this);
        detailFramesScroll.setHorizontalScrollBarEnabled(false);
        detailFramesRow = new LinearLayout(this);
        detailFramesRow.setOrientation(LinearLayout.HORIZONTAL);
        detailFramesRow.setPadding(0, dp(this, 4), 0, dp(this, 4));
        detailFramesScroll.addView(detailFramesRow, new HorizontalScrollView.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        content.addView(detailFramesScroll, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        content.addView(Ui.divider(this), new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 1)));

        LinearLayout beforeRow = new LinearLayout(this);
        beforeRow.setOrientation(LinearLayout.HORIZONTAL);
        beforeRow.setGravity(Gravity.CENTER_VERTICAL);
        beforeRow.setPadding(0, dp(this, 10), 0, dp(this, 4));
        beforeRow.addView(body("进球前保留", 15, TEXT, true), new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        detailBeforeMinus = button(this, "−", Ui.STYLE_DEFAULT);
        detailBeforeMinus.setContentDescription("减少进球前保留秒数");
        detailBeforeValue = body("6 秒", 15, TEXT, true);
        detailBeforeValue.setGravity(Gravity.CENTER);
        detailBeforeValue.setTypeface(Typeface.MONOSPACE);
        detailBeforePlus = button(this, "＋", Ui.STYLE_DEFAULT);
        detailBeforePlus.setContentDescription("增加进球前保留秒数");
        beforeRow.addView(detailBeforeMinus, new LinearLayout.LayoutParams(dp(this, 48), dp(this, 44)));
        beforeRow.addView(detailBeforeValue, new LinearLayout.LayoutParams(dp(this, 66), WRAP_CONTENT));
        beforeRow.addView(detailBeforePlus, new LinearLayout.LayoutParams(dp(this, 48), dp(this, 44)));
        content.addView(beforeRow);
        LinearLayout afterRow = new LinearLayout(this);
        afterRow.setOrientation(LinearLayout.HORIZONTAL);
        afterRow.setGravity(Gravity.CENTER_VERTICAL);
        afterRow.setPadding(0, dp(this, 4), 0, dp(this, 4));
        afterRow.addView(body("进球后保留", 15, TEXT, true), new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
        detailAfterMinus = button(this, "−", Ui.STYLE_DEFAULT);
        detailAfterMinus.setContentDescription("减少进球后保留秒数");
        detailAfterValue = body("3 秒", 15, TEXT, true);
        detailAfterValue.setGravity(Gravity.CENTER);
        detailAfterValue.setTypeface(Typeface.MONOSPACE);
        detailAfterPlus = button(this, "＋", Ui.STYLE_DEFAULT);
        detailAfterPlus.setContentDescription("增加进球后保留秒数");
        afterRow.addView(detailAfterMinus, new LinearLayout.LayoutParams(dp(this, 48), dp(this, 44)));
        afterRow.addView(detailAfterValue, new LinearLayout.LayoutParams(dp(this, 66), WRAP_CONTENT));
        afterRow.addView(detailAfterPlus, new LinearLayout.LayoutParams(dp(this, 48), dp(this, 44)));
        content.addView(afterRow);
        detailBeforeMinus.setOnClickListener(v -> changeDetailTiming(-1, true));
        detailBeforePlus.setOnClickListener(v -> changeDetailTiming(1, true));
        detailAfterMinus.setOnClickListener(v -> changeDetailTiming(-1, false));
        detailAfterPlus.setOnClickListener(v -> changeDetailTiming(1, false));
        detailHelpSub = body("应用到所有片段，不影响进球时间。", 12, DIM, false);
        detailHelpSub.setPadding(0, dp(this, 4), 0, dp(this, 6));
        content.addView(detailHelpSub);
        detailTrialBtn = button(this, "▶ 试看这个片段", Ui.STYLE_PLAIN);
        detailTrialBtn.setTextColor(TEXT);
        detailTrialBtn.setOnClickListener(v -> startDetailTrial());
        content.addView(detailTrialBtn, new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 48)));
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        LinearLayout bottom = bottomBar();
        detailApplyBtn = button(this, "应用到所有片段", Ui.STYLE_PRIMARY);
        detailApplyBtn.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 50)));
        detailApplyBtn.setOnClickListener(v -> applyDetailTiming());
        bottom.addView(detailApplyBtn);
        page.addView(bottom);
        return page;
    }

    // ---- Export page

    private final FormatCard[] exportCards = new FormatCard[4];
    private final String[] exportFormatKeys = {FORMAT_MP4, FORMAT_WEBP, FORMAT_MOTION, FORMAT_LIVE};
    private Button exportModeMergedBtn, exportModeSeparateBtn;
    private TextView exportMsg, exportSoundTitle, exportSoundSummary, exportSummary, exportTarget;
    private LinearLayout exportSoundRow;
    private GlyphView exportSoundIcon, exportSoundChevron;
    private Button exportGoBtn;

    private View buildExportPage() {
        LinearLayout page = pageRoot();
        page.addView(buildTopBar("导出设置", true, true));
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(this, 16), dp(this, 2), dp(this, 16), dp(this, 16));
        scroll.addView(content, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        String[][] defs = {
                {"MP4 视频", "保留原声或配音"},
                {"WebP 动图", "无声 · 循环播放"},
                {"Motion Photo", "Android · 开发中"},
                {"Live Photo", "iOS · 开发中"}};
        int[] glyphs = {GlyphView.FILM, GlyphView.IMAGE, GlyphView.MOTION, GlyphView.LIVE};
        for (int i = 0; i < 4; i++) {
            final String key = exportFormatKeys[i];
            FormatCard card = new FormatCard();
            card.root = new LinearLayout(this);
            card.root.setOrientation(LinearLayout.HORIZONTAL);
            card.root.setGravity(Gravity.CENTER_VERTICAL);
            card.root.setPadding(dp(this, 14), 0, dp(this, 12), 0);
            card.root.setClickable(true);
            card.root.setFocusable(true);
            card.root.setContentDescription(defs[i][0] + "，" + defs[i][1]);
            card.icon = new GlyphView(this, glyphs[i], DIM, 22);
            card.root.addView(card.icon);
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            card.title = body(defs[i][0], 15, TEXT, true);
            card.sub = body(defs[i][1], 12, DIM, false);
            texts.addView(card.title);
            texts.addView(card.sub);
            LinearLayout.LayoutParams txp = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
            txp.leftMargin = dp(this, 12);
            card.root.addView(texts, txp);
            card.check = new GlyphView(this, GlyphView.CHECK, LIME, 18);
            card.root.addView(card.check);
            card.root.setOnClickListener(v -> {
                if (job != null) return;
                exportFormat = key;
                saveDraft();
                refreshExportUi();
            });
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 68));
            clp.bottomMargin = dp(this, 8);
            content.addView(card.root, clp);
            exportCards[i] = card;
        }
        TextView modeCap = body("导出方式", 14, TEXT, true);
        modeCap.setPadding(0, dp(this, 6), 0, dp(this, 6));
        content.addView(modeCap);
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setBackground(round(0xFF1E2628, dp(this, 10), dp(this, 1), LINE));
        modeRow.setPadding(dp(this, 3), dp(this, 3), dp(this, 3), dp(this, 3));
        exportModeMergedBtn = button(this, "合成集锦", Ui.STYLE_DEFAULT);
        exportModeSeparateBtn = button(this, "每球单独", Ui.STYLE_DEFAULT);
        exportModeMergedBtn.setOnClickListener(v -> {
            if (job != null) return;
            separate = false;
            saveDraft();
            refreshExportUi();
        });
        exportModeSeparateBtn.setOnClickListener(v -> {
            if (job != null) return;
            separate = true;
            saveDraft();
            refreshExportUi();
        });
        LinearLayout.LayoutParams m1 = new LinearLayout.LayoutParams(0, dp(this, 44), 1f);
        m1.setMargins(dp(this, 2), 0, dp(this, 2), 0);
        LinearLayout.LayoutParams m2 = new LinearLayout.LayoutParams(0, dp(this, 44), 1f);
        m2.setMargins(dp(this, 2), 0, dp(this, 2), 0);
        modeRow.addView(exportModeMergedBtn, m1);
        modeRow.addView(exportModeSeparateBtn, m2);
        content.addView(modeRow, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        exportMsg = body("", 13, DIM, false);
        exportMsg.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams emp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        emp.topMargin = dp(this, 8);
        content.addView(exportMsg, emp);

        exportSoundRow = new LinearLayout(this);
        exportSoundRow.setOrientation(LinearLayout.HORIZONTAL);
        exportSoundRow.setGravity(Gravity.CENTER_VERTICAL);
        exportSoundRow.setPadding(dp(this, 12), 0, dp(this, 10), 0);
        exportSoundRow.setClickable(true);
        exportSoundRow.setFocusable(true);
        exportSoundRow.setMinimumHeight(dp(this, 52));
        exportSoundIcon = new GlyphView(this, GlyphView.SOUND, DIM, 20);
        exportSoundRow.addView(exportSoundIcon);
        exportSoundTitle = body("声音", 14, TEXT, true);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        stp.leftMargin = dp(this, 8);
        exportSoundRow.addView(exportSoundTitle, stp);
        exportSoundRow.addView(space(this));
        exportSoundSummary = body("保留原声", 13, DIM, false);
        exportSoundRow.addView(exportSoundSummary);
        exportSoundChevron = new GlyphView(this, GlyphView.CHEVRON_RIGHT, DIM, 16);
        exportSoundRow.addView(exportSoundChevron);
        exportSoundRow.setOnClickListener(v -> {
            if (job != null) return;
            if ("webp".equals(exportFormat)) return;
            openSoundPage();
        });
        LinearLayout.LayoutParams eslp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 54));
        eslp.topMargin = dp(this, 14);
        content.addView(exportSoundRow, eslp);
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        LinearLayout bottom = bottomBar();
        exportSummary = body("", 16, TEXT, true);
        bottom.addView(exportSummary);
        exportTarget = body("", 12, DIM, false);
        LinearLayout.LayoutParams etp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        etp.bottomMargin = dp(this, 8);
        bottom.addView(exportTarget, etp);
        exportGoBtn = button(this, "保存到相册", Ui.STYLE_PRIMARY);
        exportGoBtn.setLayoutParams(new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 50)));
        exportGoBtn.setOnClickListener(v -> exportGoClicked());
        bottom.addView(exportGoBtn);
        page.addView(bottom);
        return page;
    }

    // ---- Sound page

    private TextView soundSubtitle, soundFileName, soundFileDur, soundStartLabel, soundUsageLabel, soundNotes,
            soundError, soundStatus, soundLoopHint, soundLoopBtn, soundFadeBtn, soundKindTitle, soundKindSub;
    private Button soundKindMusicBtn, soundKindVoiceBtn, soundChangeBtn, soundMinusSec, soundPlusSec,
            soundLoopChip, soundFadeChip, soundSyncRestartBtn, soundSyncSourceBtn, soundAuditionBtn, soundApplyBtn;
    private LinearLayout soundPerHitWrap, soundSyncAlignRow;
    private WaveformView soundWave;
    private SeekBar soundOrigSeek, soundImpSeek;
    private TextView soundOrigValue, soundImpValue, soundAlignTo, soundSyncValue;
    private Button soundSyncMinus, soundSyncPlus;
    private LinearLayout soundKindRow;
    private final Button[] soundModeButtons = new Button[3];

    private View buildSoundPage() {
        LinearLayout page = pageRoot();
        page.addView(buildTopBar("声音", true, true));
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(this, 16), dp(this, 2), dp(this, 16), dp(this, 12));
        scroll.addView(content, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        soundSubtitle = body("", 13, DIM, false);
        content.addView(soundSubtitle);

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setBackground(round(0xFF1E2628, dp(this, 10), dp(this, 1), LINE));
        modeRow.setPadding(dp(this, 3), dp(this, 3), dp(this, 3), dp(this, 3));
        String[] modes = {"仅原声", "与原声混合", "替换原声"};
        for (int i = 0; i < 3; i++) {
            final String mode = i == 0 ? AudioSettings.MODE_ORIGINAL : (i == 1 ? AudioSettings.MODE_MIX : AudioSettings.MODE_REPLACE);
            Button b = button(this, modes[i], Ui.STYLE_DEFAULT);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            b.setOnClickListener(v -> changeSoundMode(mode));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(this, 42), 1f);
            bp.setMargins(dp(this, 2), 0, dp(this, 2), 0);
            modeRow.addView(b, bp);
            soundModeButtons[i] = b;
        }
        soundKindRow = modeRow;
        LinearLayout.LayoutParams mrp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        mrp.topMargin = dp(this, 10);
        content.addView(modeRow, mrp);

        LinearLayout fileCard = roundCard(PANEL_2, LINE, 12);
        fileCard.setOrientation(LinearLayout.HORIZONTAL);
        fileCard.setGravity(Gravity.CENTER_VERTICAL);
        fileCard.setPadding(dp(this, 12), dp(this, 8), dp(this, 8), dp(this, 8));
        fileCard.addView(new GlyphView(this, GlyphView.MUSIC, LIME, 20));
        LinearLayout fileTexts = new LinearLayout(this);
        fileTexts.setOrientation(LinearLayout.VERTICAL);
        soundFileName = body("尚未选择音频", 14, TEXT, true);
        soundFileName.setSingleLine(true);
        soundFileName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        soundFileDur = body("", 11, DIM, false);
        soundFileDur.setTypeface(Typeface.MONOSPACE);
        fileTexts.addView(soundFileName);
        fileTexts.addView(soundFileDur);
        LinearLayout.LayoutParams ftp = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        ftp.leftMargin = dp(this, 10);
        fileCard.addView(fileTexts, ftp);
        soundChangeBtn = button(this, "更换音频", Ui.STYLE_GHOST);
        soundChangeBtn.setLayoutParams(new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 40)));
        soundChangeBtn.setOnClickListener(v -> pickAudioForChange());
        fileCard.addView(soundChangeBtn);
        LinearLayout.LayoutParams fcp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        fcp.topMargin = dp(this, 10);
        content.addView(fileCard, fcp);

        soundWave = new WaveformView(this);
        soundWave.setOnStartChanged(v -> {
            if (soundDraft == null) return;
            stopAllAuditions();
            soundDraft.start = v;
            refreshSoundUi();
        });
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        wlp.topMargin = dp(this, 10);
        content.addView(soundWave, wlp);
        LinearLayout waveInfo = new LinearLayout(this);
        waveInfo.setOrientation(LinearLayout.HORIZONTAL);
        waveInfo.setGravity(Gravity.CENTER_VERTICAL);
        waveInfo.setPadding(0, dp(this, 4), 0, 0);
        soundStartLabel = body("音频起点 —", 12, DIM, false);
        soundMinusSec = button(this, "−1 秒", Ui.STYLE_PLAIN);
        soundPlusSec = button(this, "＋1 秒", Ui.STYLE_PLAIN);
        soundMinusSec.setOnClickListener(v -> nudgeSoundStart(-1.0));
        soundPlusSec.setOnClickListener(v -> nudgeSoundStart(1.0));
        soundUsageLabel = body("使用 —", 12, DIM, false);
        waveInfo.addView(soundStartLabel);
        waveInfo.addView(soundMinusSec, new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 36)));
        waveInfo.addView(soundPlusSec, new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 36)));
        waveInfo.addView(space(this));
        waveInfo.addView(soundUsageLabel);
        content.addView(waveInfo);

        LinearLayout optRow = new LinearLayout(this);
        optRow.setOrientation(LinearLayout.HORIZONTAL);
        optRow.setGravity(Gravity.CENTER_VERTICAL);
        optRow.setPadding(0, dp(this, 8), 0, 0);
        optRow.addView(body("音频用途", 12, DIM, false));
        soundKindMusicBtn = Ui.chip(this, "配乐", true);
        soundKindVoiceBtn = Ui.chip(this, "解说", false);
        soundKindMusicBtn.setOnClickListener(v -> {
            if (soundDraft == null) return;
            stopAllAuditions();
            soundDraft.kind = AudioSettings.KIND_MUSIC;
            refreshSoundUi();
        });
        soundKindVoiceBtn.setOnClickListener(v -> {
            if (soundDraft == null) return;
            stopAllAuditions();
            soundDraft.kind = AudioSettings.KIND_VOICE;
            soundDraft.loop = false;
            refreshSoundUi();
        });
        LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        kp.leftMargin = dp(this, 8);
        optRow.addView(soundKindMusicBtn, kp);
        optRow.addView(soundKindVoiceBtn, new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT));
        soundLoopChip = Ui.chip(this, "循环音频", false);
        soundFadeChip = Ui.chip(this, "结尾淡出", true);
        soundLoopChip.setOnClickListener(v -> {
            if (soundDraft == null || !soundLoopChip.isEnabled()) return;
            stopAllAuditions();
            soundDraft.loop = !soundDraft.loop;
            refreshSoundUi();
        });
        soundFadeChip.setOnClickListener(v -> {
            if (soundDraft == null) return;
            stopAllAuditions();
            soundDraft.fadeOut = !soundDraft.fadeOut;
            refreshSoundUi();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        lp.leftMargin = dp(this, 12);
        optRow.addView(soundLoopChip, lp);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        fp.leftMargin = dp(this, 8);
        optRow.addView(soundFadeChip, fp);
        content.addView(optRow);
        soundLoopHint = body("仅配乐可循环", 11, DIM, false);
        content.addView(soundLoopHint);

        soundPerHitWrap = roundCard(PANEL_2, LINE, 12);
        soundPerHitWrap.setPadding(dp(this, 12), dp(this, 10), dp(this, 12), dp(this, 10));
        LinearLayout perHead = new LinearLayout(this);
        perHead.setOrientation(LinearLayout.HORIZONTAL);
        perHead.setGravity(Gravity.CENTER_VERTICAL);
        perHead.addView(body("每球单独", 13, TEXT, true));
        soundSyncRestartBtn = button(this, "每球从头播放", Ui.STYLE_DEFAULT);
        soundSyncSourceBtn = button(this, "按原片同步", Ui.STYLE_DEFAULT);
        soundSyncRestartBtn.setOnClickListener(v -> {
            if (soundDraft == null) return;
            stopAllAuditions();
            soundDraft.perHitSync = AudioSettings.SYNC_RESTART;
            refreshSoundUi();
        });
        soundSyncSourceBtn.setOnClickListener(v -> {
            if (soundDraft == null) return;
            stopAllAuditions();
            soundDraft.perHitSync = AudioSettings.SYNC_SOURCE;
            soundDraft.loop = false;
            refreshSoundUi();
        });
        LinearLayout.LayoutParams sp1 = new LinearLayout.LayoutParams(0, dp(this, 38), 1f);
        sp1.leftMargin = dp(this, 8);
        perHead.addView(soundSyncRestartBtn, sp1);
        LinearLayout.LayoutParams sp2 = new LinearLayout.LayoutParams(0, dp(this, 38), 1f);
        sp2.leftMargin = dp(this, 6);
        perHead.addView(soundSyncSourceBtn, sp2);
        soundPerHitWrap.addView(perHead);
        soundSyncAlignRow = new LinearLayout(this);
        soundSyncAlignRow.setOrientation(LinearLayout.HORIZONTAL);
        soundSyncAlignRow.setGravity(Gravity.CENTER_VERTICAL);
        soundSyncAlignRow.setPadding(0, dp(this, 8), 0, 0);
        soundSyncAlignRow.addView(body("对齐点 原片", 12, DIM, false));
        soundSyncMinus = button(this, "−", Ui.STYLE_DEFAULT);
        soundSyncValue = body("00:00", 13, TEXT, true);
        soundSyncValue.setGravity(Gravity.CENTER);
        soundSyncValue.setTypeface(Typeface.MONOSPACE);
        soundSyncPlus = button(this, "＋", Ui.STYLE_DEFAULT);
        soundSyncMinus.setOnClickListener(v -> nudgeSyncSource(-1));
        soundSyncPlus.setOnClickListener(v -> nudgeSyncSource(1));
        soundSyncAlignRow.addView(soundSyncMinus, new LinearLayout.LayoutParams(dp(this, 44), dp(this, 38)));
        soundSyncAlignRow.addView(soundSyncValue, new LinearLayout.LayoutParams(dp(this, 62), WRAP_CONTENT));
        soundSyncAlignRow.addView(soundSyncPlus, new LinearLayout.LayoutParams(dp(this, 44), dp(this, 38)));
        soundAlignTo = body("↔ 音频起点 —", 12, DIM, false);
        LinearLayout.LayoutParams atp = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        atp.leftMargin = dp(this, 8);
        soundSyncAlignRow.addView(soundAlignTo, atp);
        soundPerHitWrap.addView(soundSyncAlignRow);
        TextView syncHelp = body("按原片时间取音：对齐点处对应音频起点，空缺部分在下方说明。", 11, DIM, false);
        LinearLayout.LayoutParams shp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        shp.topMargin = dp(this, 6);
        soundPerHitWrap.addView(syncHelp, shp);
        LinearLayout.LayoutParams phwp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        phwp.topMargin = dp(this, 10);
        content.addView(soundPerHitWrap, phwp);

        LinearLayout vols = new LinearLayout(this);
        vols.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        vlp.topMargin = dp(this, 10);
        content.addView(vols, vlp);
        LinearLayout vol1 = new LinearLayout(this);
        vol1.setOrientation(LinearLayout.VERTICAL);
        LinearLayout v1h = new LinearLayout(this);
        v1h.setOrientation(LinearLayout.HORIZONTAL);
        v1h.addView(body("现场原声", 13, TEXT, true));
        v1h.addView(space(this));
        soundOrigValue = body("35%", 12, DIM, false);
        v1h.addView(soundOrigValue);
        vol1.addView(v1h);
        soundOrigSeek = new SeekBar(this);
        soundOrigSeek.setMax(100);
        soundOrigSeek.setProgressTintList(ColorStateList.valueOf(LIME));
        soundOrigSeek.setThumbTintList(ColorStateList.valueOf(LIME));
        soundOrigSeek.setContentDescription("现场原声音量");
        soundOrigSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (updatingSound) return;
                if (soundDraft == null) return;
                stopAllAuditions();
                soundDraft.originalVolume = progress;
                soundOrigValue.setText(progress + "%");
                updateSoundAuditionStatus();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        vol1.addView(soundOrigSeek, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        LinearLayout vol2 = new LinearLayout(this);
        vol2.setOrientation(LinearLayout.VERTICAL);
        LinearLayout v2h = new LinearLayout(this);
        v2h.setOrientation(LinearLayout.HORIZONTAL);
        v2h.addView(body("导入音频", 13, TEXT, true));
        v2h.addView(space(this));
        soundImpValue = body("80%", 12, DIM, false);
        v2h.addView(soundImpValue);
        vol2.addView(v2h);
        soundImpSeek = new SeekBar(this);
        soundImpSeek.setMax(100);
        soundImpSeek.setProgressTintList(ColorStateList.valueOf(LIME));
        soundImpSeek.setThumbTintList(ColorStateList.valueOf(LIME));
        soundImpSeek.setContentDescription("导入音频音量");
        soundImpSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (updatingSound) return;
                if (soundDraft == null) return;
                stopAllAuditions();
                soundDraft.audioVolume = progress;
                soundImpValue.setText(progress + "%");
                updateSoundAuditionStatus();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        vol2.addView(soundImpSeek, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        LinearLayout.LayoutParams v1p = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        v1p.rightMargin = dp(this, 10);
        vols.addView(vol1, v1p);
        LinearLayout.LayoutParams v2p = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        v2p.leftMargin = dp(this, 10);
        vols.addView(vol2, v2p);

        soundNotes = body("", 12, DIM, false);
        soundNotes.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        nlp.topMargin = dp(this, 10);
        content.addView(soundNotes, nlp);
        soundError = body("", 13, Ui.AMBER, false);
        soundError.setVisibility(View.GONE);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        elp.topMargin = dp(this, 6);
        content.addView(soundError, elp);
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        LinearLayout bottom = bottomBar();
        soundStatus = body("", 12, DIM, false);
        LinearLayout.LayoutParams stp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        stp.bottomMargin = dp(this, 8);
        bottom.addView(soundStatus, stp);
        LinearLayout bottomRow = new LinearLayout(this);
        bottomRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        soundAuditionBtn = button(this, "▶ 试听合成效果", Ui.STYLE_GHOST);
        soundAuditionBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 48), 1f));
        soundAuditionBtn.setOnClickListener(v -> toggleSoundAudition());
        bottomRow.addView(soundAuditionBtn);
        soundApplyBtn = button(this, "应用并返回", Ui.STYLE_PRIMARY);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(0, dp(this, 48), 1f);
        ap.leftMargin = dp(this, 10);
        bottomRow.addView(soundApplyBtn, ap);
        soundApplyBtn.setOnClickListener(v -> applySound());
        bottom.addView(bottomRow);
        page.addView(bottom);
        return page;
    }

    private boolean updatingSound = false;

    // ---- Photo check page

    private TextView photoFormatTitle, photoTarget, photoCoverBadge, photoCoverName, photoCoverHelp, photoOffsetLabel,
            photoCheckTitle, photoCheckText, photoBeforeValue, photoAfterValue, photoBottomHint, photoAuditionStatus;
    private ImageView photoCoverImage;
    private FrameLayout photoCoverWrap;
    private Button photoPrevCover, photoNextCover, photoOffMinus, photoOffPlus, photoOffReset, photoAuditionBtn,
            photoBeforeMinus, photoBeforePlus, photoAfterMinus, photoAfterPlus, photoBackBtn, photoSaveBtn,
            photoPhotoRangeHelp;
    private LinearLayout photoCheckCard, photoCheckButtons, photoCoverRow;
    private TextView photoInfoNote;
    private final List<double[]> photoPieces = new ArrayList<>();
    private final List<double[]> photoCovers = new ArrayList<>();

    private View buildPhotoPage() {
        LinearLayout page = pageRoot();
        page.addView(buildTopBar("检查动态照片", true, true));
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(this, 16), dp(this, 2), dp(this, 16), dp(this, 12));
        scroll.addView(content, new ScrollView.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        photoFormatTitle = body("Motion Photo", 20, TEXT, true);
        titleRow.addView(photoFormatTitle);
        TextView previewTag = body("开发预览", 11, Ui.AMBER, true);
        previewTag.setBackground(round(Ui.AMBER_SOFT, dp(this, 8), dp(this, 1), 0xFF6B4E2A));
        previewTag.setPadding(dp(this, 8), dp(this, 3), dp(this, 8), dp(this, 3));
        LinearLayout.LayoutParams ptl = new LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        ptl.leftMargin = dp(this, 8);
        titleRow.addView(previewTag, ptl);
        content.addView(titleRow);
        photoTarget = body("", 13, DIM, false);
        LinearLayout.LayoutParams ttp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        ttp.topMargin = dp(this, 4);
        content.addView(photoTarget, ttp);

        photoCoverWrap = new FrameLayout(this);
        photoCoverWrap.setBackground(round(0xFF080B0D, dp(this, 12), dp(this, 1), LINE));
        photoCoverWrap.setClipToOutline(true);
        photoCoverImage = new ImageView(this);
        photoCoverImage.setScaleType(ImageView.ScaleType.CENTER_CROP);
        photoCoverWrap.addView(photoCoverImage, new FrameLayout.LayoutParams(MATCH_PARENT, dp(this, 190)));
        photoCoverBadge = body("封面候选", 12, TEXT, true);
        photoCoverBadge.setBackground(round(0xE60C1011, dp(this, 7), 0, 0));
        photoCoverBadge.setPadding(dp(this, 9), dp(this, 4), dp(this, 9), dp(this, 4));
        FrameLayout.LayoutParams pbl = new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
        pbl.gravity = Gravity.TOP | Gravity.START;
        pbl.setMargins(dp(this, 10), dp(this, 10), 0, 0);
        photoCoverWrap.addView(photoCoverBadge, pbl);
        LinearLayout.LayoutParams pcwp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        pcwp.topMargin = dp(this, 10);
        content.addView(photoCoverWrap, pcwp);

        photoCoverRow = new LinearLayout(this);
        photoCoverRow.setOrientation(LinearLayout.HORIZONTAL);
        photoCoverRow.setGravity(Gravity.CENTER_VERTICAL);
        photoCoverRow.setPadding(0, dp(this, 6), 0, 0);
        photoCoverRow.addView(body("封面候选", 13, DIM, false));
        photoPrevCover = button(this, "‹", Ui.STYLE_DEFAULT);
        photoPrevCover.setContentDescription("上一个进球封面");
        photoNextCover = button(this, "›", Ui.STYLE_DEFAULT);
        photoNextCover.setContentDescription("下一个进球封面");
        photoCoverName = body("—", 15, TEXT, true);
        photoCoverName.setGravity(Gravity.CENTER);
        photoPrevCover.setOnClickListener(v -> cyclePhotoCover(-1));
        photoNextCover.setOnClickListener(v -> cyclePhotoCover(1));
        photoCoverRow.addView(space(this));
        photoCoverRow.addView(photoPrevCover, new LinearLayout.LayoutParams(dp(this, 44), dp(this, 40)));
        photoCoverRow.addView(photoCoverName, new LinearLayout.LayoutParams(dp(this, 90), WRAP_CONTENT));
        photoCoverRow.addView(photoNextCover, new LinearLayout.LayoutParams(dp(this, 44), dp(this, 40)));
        content.addView(photoCoverRow);
        photoCoverHelp = body("", 12, DIM, false);
        photoCoverHelp.setLineSpacing(0, 1.2f);
        content.addView(photoCoverHelp);

        LinearLayout offRow = new LinearLayout(this);
        offRow.setOrientation(LinearLayout.HORIZONTAL);
        offRow.setGravity(Gravity.CENTER_VERTICAL);
        offRow.setPadding(0, dp(this, 6), 0, 0);
        offRow.addView(body("封面微调", 13, DIM, false));
        photoOffMinus = button(this, "−0.5 秒", Ui.STYLE_PLAIN);
        photoOffPlus = button(this, "＋0.5 秒", Ui.STYLE_PLAIN);
        photoOffReset = button(this, "复位", Ui.STYLE_PLAIN);
        photoOffsetLabel = body("+0.0 秒", 13, TEXT, true);
        photoOffsetLabel.setGravity(Gravity.CENTER);
        photoOffsetLabel.setTypeface(Typeface.MONOSPACE);
        photoOffMinus.setOnClickListener(v -> nudgePhotoOffset(-0.5));
        photoOffPlus.setOnClickListener(v -> nudgePhotoOffset(0.5));
        photoOffReset.setOnClickListener(v -> setPhotoOffset(0.0));
        offRow.addView(space(this));
        offRow.addView(photoOffMinus, new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 36)));
        offRow.addView(photoOffsetLabel, new LinearLayout.LayoutParams(dp(this, 74), WRAP_CONTENT));
        offRow.addView(photoOffPlus, new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 36)));
        offRow.addView(photoOffReset, new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 36)));
        content.addView(offRow);
        LinearLayout auditRow = new LinearLayout(this);
        auditRow.setOrientation(LinearLayout.HORIZONTAL);
        auditRow.setGravity(Gravity.CENTER_VERTICAL);
        auditRow.setPadding(0, dp(this, 4), 0, 0);
        photoAuditionBtn = button(this, "▶ 试听动态", Ui.STYLE_GHOST);
        photoAuditionBtn.setLayoutParams(new LinearLayout.LayoutParams(WRAP_CONTENT, dp(this, 42)));
        photoAuditionBtn.setOnClickListener(v -> togglePhotoAudition());
        auditRow.addView(photoAuditionBtn);
        photoAuditionStatus = body("试听按当前照片范围与声音设置生成，不写入文件。", 12, DIM, false);
        LinearLayout.LayoutParams asp = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f);
        asp.leftMargin = dp(this, 8);
        auditRow.addView(photoAuditionStatus, asp);
        content.addView(auditRow);

        LinearLayout rangeCard = roundCard(PANEL_2, LINE, 12);
        rangeCard.setPadding(dp(this, 12), dp(this, 8), dp(this, 12), dp(this, 8));
        LinearLayout rangeRow = new LinearLayout(this);
        rangeRow.setOrientation(LinearLayout.HORIZONTAL);
        rangeRow.setGravity(Gravity.CENTER_VERTICAL);
        rangeRow.addView(body("照片专用范围", 13, TEXT, true));
        photoBeforeMinus = button(this, "−", Ui.STYLE_DEFAULT);
        photoBeforeValue = body("6 秒", 13, TEXT, true);
        photoBeforeValue.setGravity(Gravity.CENTER);
        photoBeforePlus = button(this, "＋", Ui.STYLE_DEFAULT);
        photoAfterMinus = button(this, "−", Ui.STYLE_DEFAULT);
        photoAfterValue = body("3 秒", 13, TEXT, true);
        photoAfterValue.setGravity(Gravity.CENTER);
        photoAfterPlus = button(this, "＋", Ui.STYLE_DEFAULT);
        photoBeforeMinus.setOnClickListener(v -> changePhotoRange(-1, true));
        photoBeforePlus.setOnClickListener(v -> changePhotoRange(1, true));
        photoAfterMinus.setOnClickListener(v -> changePhotoRange(-1, false));
        photoAfterPlus.setOnClickListener(v -> changePhotoRange(1, false));
        rangeRow.addView(space(this));
        rangeRow.addView(body("前", 12, DIM, false));
        rangeRow.addView(photoBeforeMinus, new LinearLayout.LayoutParams(dp(this, 40), dp(this, 40)));
        rangeRow.addView(photoBeforeValue, new LinearLayout.LayoutParams(dp(this, 44), WRAP_CONTENT));
        rangeRow.addView(photoBeforePlus, new LinearLayout.LayoutParams(dp(this, 40), dp(this, 40)));
        rangeRow.addView(body("后", 12, DIM, false));
        rangeRow.addView(photoAfterMinus, new LinearLayout.LayoutParams(dp(this, 40), dp(this, 40)));
        rangeRow.addView(photoAfterValue, new LinearLayout.LayoutParams(dp(this, 44), WRAP_CONTENT));
        rangeRow.addView(photoAfterPlus, new LinearLayout.LayoutParams(dp(this, 40), dp(this, 40)));
        rangeCard.addView(rangeRow);
        photoPhotoRangeHelp = button(this, "仅影响动态照片；MP4 设置与全局勾选不变", Ui.STYLE_PLAIN);
        photoPhotoRangeHelp.setEnabled(false);
        photoPhotoRangeHelp.setTextColor(DIM);
        photoPhotoRangeHelp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        rangeCard.addView(photoPhotoRangeHelp, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        LinearLayout.LayoutParams rcp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        rcp.topMargin = dp(this, 10);
        content.addView(rangeCard, rcp);

        photoInfoNote = body(PhotoPolicy.LIMIT_NOTE, 11, DIM, false);
        LinearLayout.LayoutParams inp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        inp.topMargin = dp(this, 8);
        content.addView(photoInfoNote, inp);

        photoCheckCard = new LinearLayout(this);
        photoCheckCard.setOrientation(LinearLayout.VERTICAL);
        photoCheckCard.setPadding(dp(this, 14), dp(this, 12), dp(this, 14), dp(this, 12));
        photoCheckTitle = body("", 15, TEXT, true);
        photoCheckText = body("", 13, DIM, false);
        photoCheckText.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams ctp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        ctp.topMargin = dp(this, 4);
        photoCheckCard.addView(photoCheckTitle);
        photoCheckCard.addView(photoCheckText, ctp);
        photoCheckButtons = new LinearLayout(this);
        photoCheckButtons.setOrientation(LinearLayout.HORIZONTAL);
        photoCheckButtons.setPadding(0, dp(this, 10), 0, 0);
        photoCheckCard.addView(photoCheckButtons);
        content.addView(photoCheckCard, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        page.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f));

        LinearLayout bottom = bottomBar();
        photoBottomHint = body("", 12, DIM, false);
        photoBottomHint.setLineSpacing(0, 1.2f);
        LinearLayout.LayoutParams bhp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        bhp.bottomMargin = dp(this, 8);
        bottom.addView(photoBottomHint, bhp);
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        photoBackBtn = button(this, "返回", Ui.STYLE_GHOST);
        photoBackBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 50), 0.4f));
        photoBackBtn.setOnClickListener(v -> closePhotoBack());
        photoSaveBtn = button(this, "保存到相册", Ui.STYLE_PRIMARY);
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(0, dp(this, 50), 1f);
        sbp.leftMargin = dp(this, 10);
        photoSaveBtn.setOnClickListener(v -> savePhotoExport());
        btns.addView(photoBackBtn);
        btns.addView(photoSaveBtn, sbp);
        bottom.addView(btns);
        page.addView(bottom);
        return page;
    }

    // ------------------------------------------------------------------ page switching

    private void setPage(int page) {
        if (page != PAGE_SOUND && currentPage == PAGE_SOUND) stopAllAuditions();
        if (page != PAGE_PHOTO && currentPage == PAGE_PHOTO) stopAllAuditions();
        if (currentPage == PAGE_DETAIL && page != PAGE_DETAIL && player != null) {
            player.setVideoTextureView(reviewTexture);
        }
        currentPage = page;
        for (int i = 0; i < pages.length; i++) {
            if (pages[i] != null) pages[i].setVisibility(i == page ? View.VISIBLE : View.GONE);
        }
        if (page == PAGE_REVIEW) {
            applyReviewLayout();
            reviewDraftBtn.setVisibility(View.VISIBLE);
        }
        if (page == PAGE_ANALYZE) handler.postDelayed(this::refreshAnalyzeStale, 0);
    }

    private boolean hasDraftOrEvents() {
        return scanned || !events.isEmpty();
    }

    // ================================================================== import / draft

    private void chooseVideo() {
        if (job != null) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("video/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PICK);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "没有找到可用的文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            startImport(data.getData());
        } else if (requestCode == REQ_PICK_AUDIO && resultCode == RESULT_OK && data != null && data.getData() != null) {
            handleAudioPicked(data.getData());
        } else if (requestCode == REQ_PICK_AUDIO) {
            // canceling the picker keeps the previous scheme
            pendingAudioMode = null;
        }
    }

    private void startImport(Uri uri) {
        if (job != null) return;
        saveDraft();
        final Context app = getApplicationContext();
        String name = "视频.mp4";
        long size = -1;
        try (Cursor cursor = app.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int di = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (di >= 0 && !cursor.isNull(di)) name = cursor.getString(di);
                int si = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (si >= 0 && !cursor.isNull(si)) size = cursor.getLong(si);
            }
        } catch (Exception ignored) {}
        if (name == null || name.trim().isEmpty()) name = "视频.mp4";
        if (size > 0) {
            long free = -1;
            try { free = new StatFs(app.getFilesDir().getPath()).getAvailableBytes(); } catch (Exception ignored) {}
            long margin = 8L * 1024 * 1024;
            if (free >= 0 && free < size + margin) {
                long needMb = (size + 1048575) / 1048576;
                long freeMb = free / 1048576;
                long gapMb = Math.max(1, ((size + margin - free) + 1048575) / 1048576);
                new AlertDialog.Builder(this).setTitle("空间不足")
                        .setMessage(String.format(Locale.US, "导入这段录像需要约 %d MB，可用 %d MB，缺口约 %d MB。\n请清理空间后再试。", needMb, freeMb, gapMb))
                        .setPositiveButton("知道了", null).show();
                return;
            }
        }
        final String display = name;
        final long totalSize = size;
        final int jobId = ++jobSeq;
        final Job thisJob = new Job(jobId, "import", currentPage);
        importPrevPage = currentPage;
        importBaseName = name;
        configureAnalyzeForImport(name, totalSize, jobId);
        thisJob.began = System.currentTimeMillis();
        thisJob.lastUpdate = thisJob.began;
        job = thisJob;
        setPage(PAGE_ANALYZE);
        handler.removeCallbacks(elapsedTicker);
        handler.post(elapsedTicker);
        Thread thread = new Thread(() -> {
            File part = null;
            try {
                ContentResolver resolver = app.getContentResolver();
                String ext = extensionOf(display, app, uri);
                String hash = DraftStore.sha256(uri + ":" + totalSize + ":" + display).substring(0, 24);
                File dir = new File(app.getFilesDir(), "videos");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建本机缓存目录");
                File dest = new File(dir, hash + "." + ext);
                boolean reused = dest.isFile() && dest.length() > 0 && (totalSize <= 0 || dest.length() == totalSize);
                if (!reused) {
                    part = new File(dir, dest.getName() + ".part");
                    long copied = 0, lastPost = 0;
                    try (InputStream in = resolver.openInputStream(uri)) {
                        if (in == null) throw new IOException("无法打开所选视频");
                        try (FileOutputStream out = new FileOutputStream(part)) {
                            byte[] buffer = new byte[256 * 1024];
                            for (int n; (n = in.read(buffer)) != -1; ) {
                                if (thisJob.cancel.get()) throw new CancellationException();
                                out.write(buffer, 0, n);
                                copied += n;
                                long now = System.nanoTime();
                                if (now - lastPost > 200_000_000L) {
                                    lastPost = now;
                                    int percent = totalSize > 0 ? (int) Math.min(94, copied * 94 / totalSize) : 35;
                                    String detail = totalSize > 0
                                            ? String.format(Locale.US, "已复制 %.1f / %.1f MB", copied / 1048576.0, totalSize / 1048576.0)
                                            : String.format(Locale.US, "已复制 %.1f MB", copied / 1048576.0);
                                    postImportProgress(jobId, percent, detail);
                                }
                            }
                            out.flush();
                            try { out.getFD().sync(); } catch (IOException ignored) {}
                        }
                    }
                    if (dest.exists()) dest.delete();
                    try {
                        Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException e) {
                        if (!part.renameTo(dest)) throw e;
                    }
                    part = null;
                }
                if (thisJob.cancel.get()) throw new CancellationException();
                postImportProgress(jobId, 97, "正在读取视频信息");
                VideoScan.Video meta = VideoScan.inspect(app, Uri.fromFile(dest));
                final File finalDest = dest;
                final long finalSize = dest.length();
                handler.post(() -> onImportDone(jobId, finalDest, display, meta, finalSize));
            } catch (CancellationException e) {
                if (part != null) part.delete();
                handler.post(() -> onImportCancelled(jobId));
            } catch (Throwable e) {
                if (part != null) part.delete();
                Log.w(TAG, "import failed", e);
                String message = e.getMessage();
                if (message == null || message.isEmpty()) message = "无法读取所选视频。";
                final String finalMessage = message;
                handler.post(() -> onImportFailed(jobId, finalMessage));
            }
        }, "hoopcut-import");
        thisJob.thread = thread;
        thread.start();
    }

    private static String extensionOf(String name, Context context, Uri uri) {
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            String ext = name.substring(dot + 1).toLowerCase(Locale.US);
            if (ext.matches("[a-z0-9]{1,5}")) return ext;
        }
        try {
            String mime = context.getContentResolver().getType(uri);
            if (mime != null) {
                String ext = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
                if (ext != null && ext.matches("[a-z0-9]{1,5}")) return ext;
            }
        } catch (Exception ignored) {}
        return "mp4";
    }

    private void configureAnalyzeForImport(String name, long size, int jobId) {
        analyzeRunning.setVisibility(View.VISIBLE);
        analyzeInterrupted.setVisibility(View.GONE);
        analyzeBottomBar.setVisibility(View.VISIBLE);
        analyzeBarTitle.setText("正在导入");
        analyzeFileName.setText(name);
        analyzeFileMeta.setText("正在复制到本机私有目录…");
        analyzeFileThumb.setImageDrawable(null);
        loadFrameIntoTextViewLater(null);
        analyzeStageTitle.setText("正在复制视频");
        analyzeStepLabel.setText("");
        analyzePercent.setText("0%");
        analyzeBar.setPercent(0);
        analyzeElapsed.setText("已用 00:00");
        analyzeEstimate.setVisibility(View.GONE);
        analyzeStepsBox.setVisibility(View.VISIBLE);
        analyzeStep1.setText(size > 0 ? String.format(Locale.US, "已复制 0.0 / %.1f MB", size / 1048576.0) : "已复制 0.0 MB");
        analyzeStep1.setTextColor(DIM);
        analyzeStep1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        analyzeStep1.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        analyzeStep2.setVisibility(View.GONE);
        analyzeRetryNote.setVisibility(View.GONE);
        analyzeStaleNote.setVisibility(View.GONE);
        analyzeStepsBox.setVisibility(View.VISIBLE);
        analyzeForegroundCard.setVisibility(View.GONE);
        analyzeCancelBtn.setText("取消导入");
        analyzeCancelBtn.setEnabled(true);
    }

    private void loadFrameIntoTextViewLater(String ignored) {
        // The import preview thumbnail is filled by applyLoadedVideo; keep the placeholder label here.
        analyzeFilePlaceholder.setText("…");
        analyzeFilePlaceholder.setVisibility(View.VISIBLE);
    }

    private void postImportProgress(int jobId, int percent, String detail) {
        handler.post(() -> {
            if (job == null || job.id != jobId) return;
            job.lastUpdate = System.currentTimeMillis();
            int shown = Math.max(0, Math.min(99, percent));
            analyzePercent.setText(shown + "%");
            analyzeBar.setPercent(shown);
            analyzeStep1.setText(detail);
            refreshAnalyzeStale();
        });
    }

    private void onImportDone(int jobId, File file, String name, VideoScan.Video meta, long size) {
        if (job == null || job.id != jobId) return;
        job = null;
        handler.removeCallbacks(elapsedTicker);
        applyLoadedVideo(file, name, meta, size);
    }

    private void onImportCancelled(int jobId) {
        if (job == null || job.id != jobId) return;
        Job done = job;
        job = null;
        handler.removeCallbacks(elapsedTicker);
        setPage(done.oldPage == PAGE_ANALYZE ? PAGE_INTRO : done.oldPage);
    }

    private void onImportFailed(int jobId, String message) {
        if (job == null || job.id != jobId) return;
        Job done = job;
        job = null;
        handler.removeCallbacks(elapsedTicker);
        setPage(done.oldPage == PAGE_ANALYZE ? PAGE_INTRO : done.oldPage);
        showErrorDialog("无法导入", message);
    }

    private void applyLoadedVideo(File file, String name, VideoScan.Video meta, long size) {
        if (player != null) {
            player.stop();
            player.clearMediaItems();
        }
        stopAllAuditions();
        hasVideo = true;
        videoFile = file;
        displayName = name;
        video = meta;
        limitMs = null; cursorMs = 0; previewMode = null; previewIndex = -1;
        events.clear();
        scanned = false;
        selectedHit = -1;
        filterMode = 0;
        before = DraftStore.BEFORE_DEFAULT; after = DraftStore.AFTER_DEFAULT; modeIndex = 0;
        exportFormat = FORMAT_MP4; separate = false;
        audio = AudioSettings.defaults();
        photoBefore = -1; photoAfter = -1; photoCoverHit = 0; photoCoverOffset = 0.0; photoCoverTouched = false;
        draftOk = true;
        draftFile = DraftStore.fileFor(this, file);
        DraftStore.Saved saved = DraftStore.load(draftFile);
        hasDraft = false;
        if (saved != null) {
            modeIndex = saved.mode;
            before = saved.before;
            after = saved.after;
            scanned = saved.scanned;
            events.addAll(saved.events);
            exportFormat = saved.exportFormat;
            separate = saved.separate;
            audio = saved.audio.normalized();
            photoBefore = saved.photoBefore;
            photoAfter = saved.photoAfter;
            photoCoverHit = saved.photoCoverHit;
            photoCoverOffset = saved.photoCoverOffset;
            photoCoverTouched = saved.photoCoverTouched;
            hasDraft = scanned || !events.isEmpty();
        }
        refreshAudioDurationIfNeeded();
        selectedHit = firstKeptIndex();
        reviewAspectBox.setAspect(meta.displayWidth(), Math.max(1, meta.displayHeight()));
        detailAspectBox.setAspect(meta.displayWidth(), Math.max(1, meta.displayHeight()));
        preparePlayerForVideo();
        refreshPrepareUi();
        updateDraftButton();
        analyzeFileMeta.setText(stampMs(meta.durationMs()) + " · " + MODE_LABELS[modeIndex] + "机位");
        analyzeFileName.setText(name);
        startPreparePreviewLoad();
        setPage(PAGE_PREPARE);
    }

    private void refreshAudioDurationIfNeeded() {
        if (audio.file != null && (audio.duration <= 0 || !new File(audio.file).isFile())) {
            audio = audio.normalized();
            if (audio.file != null && new File(audio.file).isFile()) {
                double d = AudioStore.durationSeconds(audio.file);
                if (d > 0) audio.duration = d;
            }
        }
    }

    private int firstKeptIndex() {
        for (int i = 0; i < events.size(); i++) if (events.get(i).keep) return i;
        return events.isEmpty() ? -1 : 0;
    }

    private int keptCount() {
        int n = 0;
        for (Hit h : events) if (h.keep) n++;
        return n;
    }

    private int pendingCount() {
        int n = 0;
        for (Hit h : events) if (h.pending()) n++;
        return n;
    }

    private int focusKeptIndex() {
        List<Integer> keptIdx = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) if (events.get(i).keep) keptIdx.add(i);
        if (selectedHit >= 0 && keptIdx.contains(selectedHit)) return keptIdx.indexOf(selectedHit);
        return 0;
    }

    private void saveDraft() {
        if (!hasVideo || draftFile == null) return;
        try {
            DraftStore.save(draftFile, events, before, after, scanned, modeIndex, audio, exportFormat, separate,
                    photoBefore, photoAfter, photoCoverHit, photoCoverOffset, photoCoverTouched);
            draftOk = true;
        } catch (IOException e) {
            draftOk = false;
            Log.w(TAG, "draft save failed", e);
        }
        updateDraftButton();
    }

    private void updateDraftButton() {
        if (reviewDraftBtn == null) return;
        if (draftOk) {
            reviewDraftBtn.setText("草稿已保存");
            reviewDraftBtn.setTextColor(DIM);
            reviewDraftBtn.setContentDescription("复核记录已自动保存");
        } else {
            reviewDraftBtn.setText("草稿未保存 · 重试");
            reviewDraftBtn.setTextColor(Ui.AMBER);
            reviewDraftBtn.setContentDescription("草稿未能保存，点击重试");
        }
    }

    private void retrySaveDraft() {
        if (!hasVideo) return;
        saveDraft();
        if (draftOk) Toast.makeText(this, "草稿已保存", Toast.LENGTH_SHORT).show();
        else showErrorDialog("草稿未能保存", "复核记录未能保存，请检查存储空间。本次选择仍保留在内存中，可点击顶栏重试。");
    }

    // ================================================================== prepare page logic

    private String previewTag = null;

    private void startPreparePreviewLoad() {
        if (!hasVideo) return;
        preparePreview.setImageDrawable(null);
        preparePreviewNote.setVisibility(View.VISIBLE);
        preparePreviewNote.setText("正在读取首帧…");
        preparePreviewBadge.setText(stampMs(durationMs()));
        final String path = videoFile.getAbsolutePath();
        final String tag = "prep:" + path;
        previewTag = tag;
        preparePreview.setTag(tag);
        thumbExecutor.execute(() -> {
            Bitmap bmp = null;
            MediaMetadataRetriever r = null;
            try {
                r = new MediaMetadataRetriever();
                r.setDataSource(path);
                Bitmap raw = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (raw != null) {
                    int w = widthPx();
                    int h = Math.max(1, Math.round(w * raw.getHeight() / (float) raw.getWidth()));
                    bmp = Bitmap.createScaledBitmap(raw, w, h, true);
                    if (bmp != raw) raw.recycle();
                }
            } catch (Throwable ignored) {
            } finally {
                if (r != null) try { r.release(); } catch (Exception ignored) {}
            }
            final Bitmap out = bmp;
            handler.post(() -> {
                if (!tag.equals(previewTag) || preparePreview == null) return;
                if (out != null) {
                    preparePreview.setImageBitmap(out);
                    preparePreviewNote.setVisibility(View.GONE);
                } else {
                    preparePreviewNote.setText("无法预览，换一段视频");
                }
            });
        });
    }

    private void refreshPrepareUi() {
        if (!hasVideo || video == null) return;
        prepareName.setText(displayName);
        String res;
        int h = Math.max(video.displayWidth(), video.displayHeight());
        int w = Math.min(video.displayWidth(), video.displayHeight());
        if (h >= 1080) res = "1080p";
        else if (h >= 720) res = "720p";
        else res = video.displayWidth() + "×" + video.displayHeight();
        prepareMeta.setText(res + " · " + (video.hasAudio() ? "有原声" : "无原声") + " · 已复制到本机");
        for (int i = 0; i < 3; i++) {
            styleSegment(prepareModeButtons[i], i == modeIndex);
            prepareModeButtons[i].setContentDescription(MODE_LABELS[i] + "识别，" + MODE_HELP[i] + (i == modeIndex ? "，已选中" : ""));
        }
        prepareDurationValue.setText("前 " + before + " 秒 / 后 " + after + " 秒 ›");
        prepareDurationRow.setContentDescription("片段时长，前 " + before + " 秒，后 " + after + " 秒，点击调整");
        prepareDraftCard.setVisibility(hasDraft ? View.VISIBLE : View.GONE);
        prepareBottomRow.removeAllViews();
        if (hasDraft) {
            int kept = keptCount();
            prepareDraftBody.setText("已选 " + kept + " / " + events.size() + " 个进球 · "
                    + (scanned ? "已识别完成" : "识别尚未完成") + "。\n优先继续复核上次的选择；「重新识别」会保留手动标记与 1 秒内勾选状态。");
            prepareContinueBtn.setText("继续复核（已选 " + kept + " 球）");
            prepareRestartBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 50), 0.42f));
            prepareContinueBtn.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 50), 1f));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, dp(this, 50), 0.42f);
            prepareBottomRow.addView(prepareRestartBtn, rp);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, dp(this, 50), 1f);
            cp.leftMargin = dp(this, 10);
            prepareBottomRow.addView(prepareContinueBtn, cp);
            prepareStartBtn.setVisibility(View.GONE);
        } else {
            prepareStartBtn.setVisibility(View.VISIBLE);
            prepareBottomRow.addView(prepareStartBtn, new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 50)));
        }
    }

    private void styleSegment(Button b, boolean selected) {
        b.setBackground(selected
                ? round(0xFF2A3322, dp(this, 8), dp(this, 1), 0xFF5D7434)
                : round(0, dp(this, 8), 0, 0));
        b.setTextColor(selected ? LIME : DIM);
    }

    // ================================================================== analyze

    private void analyze() {
        if (!hasVideo || job != null || video == null) return;
        saveDraft();
        stopAllAuditions();
        if (player != null) player.pause();
        final int jobId = ++jobSeq;
        final Job thisJob = new Job(jobId, "analyze", hasDraftOrEvents() ? PAGE_REVIEW : PAGE_PREPARE);
        thisJob.began = System.currentTimeMillis();
        thisJob.lastUpdate = thisJob.began;
        job = thisJob;
        analyzeRetrying = false;
        analyzeBasePercent = 0;
        configureAnalyzeRunning();
        analyzeFileName.setText(displayName);
        analyzeFileMeta.setText(stampMs(durationMs()) + " · " + MODE_LABELS[modeIndex] + "机位");
        analyzeFileThumb.setImageDrawable(null);
        analyzeFilePlaceholder.setText(stampMs(Math.min(cursorMs, durationMs())));
        loadThumbAsync(videoFile.getAbsolutePath(), cursorMs / 1000.0, analyzeFileThumb, analyzeFilePlaceholder, dp(this, 164), dp(this, 96));
        setPage(PAGE_ANALYZE);
        handler.removeCallbacks(elapsedTicker);
        handler.post(elapsedTicker);
        final Uri source = Uri.fromFile(videoFile);
        final VideoScan.Video meta = video;
        final Shots.Mode mode = Shots.Mode.values()[Math.max(0, Math.min(2, modeIndex))];
        Thread thread = new Thread(() -> {
            try {
                List<Shots.Event> hits = VideoScan.analyze(getApplicationContext(), source, meta, mode,
                        thisJob.cancel::get, (percent, detail) -> postAnalyzeProgress(jobId, percent, detail));
                handler.post(() -> onAnalyzeDone(jobId, hits, null));
            } catch (CancellationException e) {
                handler.post(() -> onAnalyzeCancelled(jobId));
            } catch (Throwable e) {
                Log.w(TAG, "analyze failed", e);
                String message = e.getMessage();
                if (message == null || message.isEmpty()) message = e.getClass().getSimpleName();
                final String finalMessage = message;
                handler.post(() -> onAnalyzeDone(jobId, null, finalMessage));
            }
        }, "hoopcut-analyze");
        thisJob.thread = thread;
        thread.start();
    }

    private void configureAnalyzeRunning() {
        analyzeRunning.setVisibility(View.VISIBLE);
        analyzeInterrupted.setVisibility(View.GONE);
        analyzeBottomBar.setVisibility(View.VISIBLE);
        analyzeBarTitle.setText("识别进球");
        analyzeStageTitle.setText("正在寻找投篮");
        analyzeStepLabel.setText("第 1 步 / 共 2 步");
        analyzePercent.setText("0%");
        analyzeBar.setPercent(0);
        analyzeElapsed.setText("已用 00:00");
        analyzeEstimate.setVisibility(View.GONE);
        analyzeEstimate.setText("");
        analyzeStepsBox.setVisibility(View.VISIBLE);
        analyzeStep1.setText("◷  正在寻找可能的投篮");
        analyzeStep1.setTextColor(TEXT);
        analyzeStep2.setText("○  正在核对投篮");
        analyzeStep2.setTextColor(Ui.DIM2);
        analyzeStep2.setVisibility(View.VISIBLE);
        analyzeRetryNote.setVisibility(View.GONE);
        analyzeStaleNote.setVisibility(View.GONE);
        analyzeForegroundCard.setVisibility(View.VISIBLE);
        analyzeCancelBtn.setText("取消识别");
        analyzeCancelBtn.setEnabled(true);
    }

    private void postAnalyzeProgress(int jobId, int percent, String detail) {
        handler.post(() -> {
            if (job == null || job.id != jobId) return;
            job.lastUpdate = System.currentTimeMillis();
            boolean retry = detail != null && detail.contains("重试");
            if (retry) {
                analyzeRetrying = true;
                analyzeRetryNote.setVisibility(View.VISIBLE);
                analyzeEstimate.setText("");
            } else if (analyzeRetrying && percent > 0) {
                analyzeRetrying = false;
                analyzeRetryNote.setVisibility(View.GONE);
            }
            analyzeBasePercent = percent;
            int shown = Math.min(99, Math.max(0, percent));
            analyzeBar.setPercent(shown);
            analyzePercent.setText(shown + "%");
            boolean phase2 = !analyzeRetrying && (percent >= 42 || (detail != null && (detail.contains("精扫") || detail.contains("核对"))));
            if (phase2) {
                analyzeStageTitle.setText("正在核对投篮");
                analyzeStepLabel.setText("第 2 步 / 共 2 步");
                analyzeStep1.setText("✓  已找完可能的投篮");
                analyzeStep1.setTextColor(LIME);
                analyzeStep2.setText("◷  正在检查球有没有穿过篮筐");
                analyzeStep2.setTextColor(TEXT);
            } else if (!analyzeRetrying) {
                analyzeStageTitle.setText("正在寻找投篮");
                analyzeStepLabel.setText("第 1 步 / 共 2 步");
                analyzeStep1.setText("◷  正在寻找可能的投篮");
                analyzeStep1.setTextColor(TEXT);
                analyzeStep2.setText("○  正在核对投篮");
                analyzeStep2.setTextColor(Ui.DIM2);
            }
            refreshAnalyzeStale();
        });
    }

    private void refreshAnalyzeStale() {
        if (job == null) return;
        if (!"analyze".equals(job.kind)) return;
        long now = System.currentTimeMillis();
        int percent = Math.min(99, analyzeBasePercent);
        long elapsedSec = Math.max(0, (now - job.began) / 1000);
        if (elapsedSec >= 8 && percent >= 8 && !analyzeRetrying) {
            long remaining = Math.round(elapsedSec * (100 - percent) / (double) percent);
            if (remaining >= 45) {
                long minutes = Math.max(1, Math.round(remaining / 60.0));
                analyzeEstimate.setText("约剩 " + minutes + " 分钟");
                analyzeEstimate.setVisibility(View.VISIBLE);
            } else {
                analyzeEstimate.setVisibility(View.GONE);
            }
        } else {
            analyzeEstimate.setVisibility(View.GONE);
        }
        if (job.cancel.get()) {
            analyzeStaleNote.setText("正在停止并清理临时结果…");
            analyzeStaleNote.setVisibility(View.VISIBLE);
            return;
        }
        long stale = (now - job.lastUpdate) / 1000;
        if (stale >= 8) {
            analyzeStaleNote.setText("最近更新 " + stale + " 秒前 · 仍在处理，可继续等待或取消。");
            analyzeStaleNote.setVisibility(View.VISIBLE);
        } else {
            analyzeStaleNote.setVisibility(View.GONE);
        }
    }

    private void onAnalyzeDone(int jobId, List<Shots.Event> hits, String error) {
        if (job == null || job.id != jobId) return;
        Job done = job;
        job = null;
        handler.removeCallbacks(elapsedTicker);
        if (error != null) {
            setPage(done.oldPage == PAGE_REVIEW && hasDraftOrEvents() ? PAGE_REVIEW : PAGE_PREPARE);
            if (done.oldPage == PAGE_REVIEW) { refreshReviewRows(); updateReviewUi(); } else refreshPrepareUi();
            showErrorDialog("任务没有完成", error.length() > 600 ? error.substring(0, 600) : error);
            return;
        }
        analyzeBar.setPercent(100);
        analyzePercent.setText("100%");
        detected(hits);
    }

    private void onAnalyzeCancelled(int jobId) {
        if (job == null || job.id != jobId) return;
        job = null;
        handler.removeCallbacks(elapsedTicker);
        analyzeRunning.setVisibility(View.GONE);
        analyzeInterrupted.setVisibility(View.VISIBLE);
        analyzeBottomBar.setVisibility(View.GONE);
        analyzeBackDraftBtn.setText(hasDraftOrEvents() ? "返回草稿" : "返回准备");
    }

    private void analyzeBackToDraft() {
        if (hasDraftOrEvents()) enterReview();
        else { refreshPrepareUi(); setPage(PAGE_PREPARE); }
    }

    private void detected(List<Shots.Event> hits) {
        List<Hit> old = new ArrayList<>(events);
        List<Hit> merged = new ArrayList<>();
        for (Hit hit : old) if (hit.manual) merged.add(hit);
        double durationSec = durationMs() / 1000.0;
        for (Shots.Event event : hits) {
            double t = event.seconds();
            if (!(t >= 0 && t <= durationSec)) continue;
            boolean close = false;
            for (Hit existing : merged) {
                if (Math.abs(existing.time - t) < 1) { close = true; break; }
            }
            if (close) continue;
            Hit previous = null;
            for (Hit existing : old) {
                if (!existing.manual && Math.abs(existing.time - t) < 1) { previous = existing; break; }
            }
            boolean keep = previous == null || previous.keep;
            String source = event.pending() ? "coarse" : "refined";
            merged.add(new Hit(t, keep, false, source));
        }
        events.clear();
        events.addAll(merged);
        events.sort((a, b) -> Double.compare(a.time, b.time));
        scanned = true;
        filterMode = 0;
        previewMode = null; previewIndex = -1; limitMs = null;
        selectedHit = firstKeptIndex();
        hasDraft = true;
        saveDraft();
        refreshPrepareUi();
        enterReview();
    }

    private void requestCancelJob() {
        Job current = job;
        if (current == null || current.cancel.get()) return;
        if ("export".equals(current.kind)) {
            new AlertDialog.Builder(this)
                    .setTitle("取消导出？")
                    .setMessage("取消后尚未完成的导出会停止，未发布的临时文件会被清理。")
                    .setPositiveButton("继续导出", null)
                    .setNegativeButton("取消导出", (d, w) -> cancelJob())
                    .show();
            return;
        }
        String title = "analyze".equals(current.kind) ? "停止这次识别？" : "停止导入？";
        String msg = "analyze".equals(current.kind)
                ? "本次进度会丢失。已保存的复核记录仍可打开。"
                : "本次导入会中断，未复制完的临时文件会被清理。";
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("继续等待", null)
                .setNegativeButton("analyze".equals(current.kind) ? "停止识别" : "停止导入", (d, w) -> cancelJob())
                .show();
    }

    private void cancelJob() {
        Job current = job;
        if (current == null || current.cancel.get()) return;
        current.cancel.set(true);
        if ("export".equals(current.kind)) {
            Exporter running = exporter;
            if (running != null) running.cancel();
            WebpExporter runningWebp = webpExporter;
            if (runningWebp != null) runningWebp.cancel();
            if (resultTitle != null) resultTitle.setText("正在取消…");
            if (resultButtons != null) resultButtons.setVisibility(View.GONE);
        } else {
            if (analyzeCancelBtn != null) {
                analyzeCancelBtn.setText("正在取消…");
                analyzeCancelBtn.setEnabled(false);
            }
            if (current.thread != null) current.thread.interrupt();
            if ("analyze".equals(current.kind)) refreshAnalyzeStale();
        }
    }

    private final Runnable elapsedTicker = new Runnable() {
        @Override public void run() {
            if (job == null) return;
            long sec = Math.max(0, (System.currentTimeMillis() - job.began) / 1000);
            if ("analyze".equals(job.kind) || "import".equals(job.kind)) {
                analyzeElapsed.setText("已用 " + stampMs(sec * 1000));
            }
            refreshAnalyzeStale();
            handler.postDelayed(this, 1000);
        }
    };

    // ================================================================== review page logic

    private void enterReview() {
        if (!hasVideo) return;
        events.sort((a, b) -> Double.compare(a.time, b.time));
        if (selectedHit < 0 || selectedHit >= events.size()) selectedHit = firstKeptIndex();
        filterMode = 0;
        previewMode = null; previewIndex = -1; limitMs = null;
        player.setVideoTextureView(reviewTexture);
        setPage(PAGE_REVIEW);
        applyReviewLayout();
        rebuildReviewRows();
        updateReviewUi();
        scrollToReviewRow(selectedHit);
    }

    private void showReviewMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add("识别设置");
        menu.getMenu().add("更换视频");
        menu.getMenu().add("使用说明");
        menu.setOnMenuItemClickListener(item -> {
            String title = String.valueOf(item.getTitle());
            if ("识别设置".equals(title)) { setPage(PAGE_PREPARE); refreshPrepareUi(); }
            else if ("更换视频".equals(title)) chooseVideo();
            else showHelp();
            return true;
        });
        menu.show();
    }

    private void rebuildReviewRows() {
        updatingRows = true;
        reviewListContainer.removeAllViews();
        reviewRows.clear();
        reviewRowsByIndex.clear();
        List<Integer> visible = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) {
            if (filterMode == 0 || events.get(i).pending()) visible.add(i);
        }
        if (visible.isEmpty()) {
            TextView empty = body(events.isEmpty()
                    ? "没有找到进球。\n可调整机位与时长后重新识别，或在下方「＋ 补记」。"
                    : "没有需要核对的进球。\n切回「全部」可查看与勾选其他候选。", 14, DIM, false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(this, 12), dp(this, 30), dp(this, 12), dp(this, 30));
            reviewListContainer.addView(empty, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        }
        for (final int index : visible) {
            final Hit hit = events.get(index);
            ReviewRow rr = new ReviewRow();
            rr.index = index;
            rr.row = new LinearLayout(this);
            rr.row.setOrientation(LinearLayout.HORIZONTAL);
            rr.row.setGravity(Gravity.CENTER_VERTICAL);
            rr.row.setPadding(dp(this, 2), dp(this, 4), dp(this, 10), dp(this, 4));
            rr.row.setClickable(true);
            rr.row.setFocusable(true);
            rr.row.setMinimumHeight(dp(this, 66));
            rr.bar = new View(this);
            rr.bar.setBackgroundColor(LIME);
            rr.bar.setVisibility(View.INVISIBLE);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(this, 3), dp(this, 42));
            barLp.rightMargin = dp(this, 3);
            rr.row.addView(rr.bar, barLp);
            rr.check = new HitCheckBox(this);
            rr.check.setChecked(hit.keep);
            rr.check.setContentDescription(checkDescription(index, hit.keep));
            rr.row.addView(rr.check, new LinearLayout.LayoutParams(dp(this, 44), dp(this, 64)));
            rr.thumbBox = new FrameLayout(this);
            rr.thumbBox.setBackground(round(0xFF1D2528, dp(this, 6), 0, 0));
            rr.thumbBox.setClipToOutline(true);
            rr.thumb = new ImageView(this);
            rr.thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            rr.thumbBox.addView(rr.thumb, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
            rr.thumbPlaceholder = body(stampMs(Math.round(hit.time * 1000)), 10, DIM, false);
            rr.thumbPlaceholder.setGravity(Gravity.CENTER);
            rr.thumbBox.addView(rr.thumbPlaceholder, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(this, 66), dp(this, 40));
            tlp.rightMargin = dp(this, 10);
            rr.row.addView(rr.thumbBox, tlp);
            rr.time = body(stampMs(Math.round(hit.time * 1000)), 15, TEXT, true);
            rr.time.setTypeface(Typeface.MONOSPACE);
            rr.time.setMinWidth(dp(this, 52));
            rr.row.addView(rr.time);
            rr.kind = body("", 13, DIM, false);
            rr.kind.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            rr.row.addView(rr.kind, new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f));
            rr.row.setOnClickListener(v -> {
                previewHit(index, "quick");
                if (lowLandscapeMode) { listExpanded = false; applyReviewLayout(); }
            });
            rr.check.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (updatingRows) return;
                onRowToggled(index, isChecked);
            });
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 66));
            rowLp.bottomMargin = dp(this, 3);
            reviewListContainer.addView(rr.row, rowLp);
            reviewRows.add(rr);
            reviewRowsByIndex.put(index, rr);
            rr.thumbPlaceholder.setText(stampMs(Math.round(hit.time * 1000)));
            rr.thumbPlaceholder.setVisibility(View.VISIBLE);
            loadThumbAsync(videoFile.getAbsolutePath(), hit.time, rr.thumb, rr.thumbPlaceholder, dp(this, 132), dp(this, 80));
        }
        updatingRows = false;
        refreshReviewRows();
    }

    private String checkDescription(int index, boolean checked) {
        return "第 " + (index + 1) + " 球，保留，" + (checked ? "已勾选" : "未勾选");
    }

    private static String spokenTime(double seconds) {
        int s = Math.max(0, (int) Math.round(seconds));
        int m = s / 60, r = s % 60;
        if (m > 0) return r > 0 ? m + " 分 " + r + " 秒" : m + " 分";
        return r + " 秒";
    }

    private void refreshReviewRows() {
        updatingRows = true;
        for (int i = 0; i < reviewRows.size(); i++) {
            ReviewRow rr = reviewRows.get(i);
            int idx = rr.index;
            if (idx < 0 || idx >= events.size()) continue;
            Hit h = events.get(idx);
            boolean active = idx == selectedHit;
            rr.check.setChecked(h.keep);
            rr.check.setContentDescription(checkDescription(idx, h.keep));
            rr.bar.setVisibility(active ? View.VISIBLE : View.INVISIBLE);
            rr.row.setBackground(active ? round(Ui.ROW_BG, dp(this, 10), 0, 0) : round(0, dp(this, 10), 0, 0));
            rr.time.setText(stampMs(Math.round(h.time * 1000)));
            rr.time.setTextColor(h.keep ? TEXT : Ui.DIM2);
            rr.thumb.setAlpha(h.keep ? 1f : 0.58f);
            rr.thumbPlaceholder.setAlpha(h.keep ? 1f : 0.58f);
            String kind;
            int color;
            if (!h.keep) { kind = "已排除"; color = Ui.DIM2; }
            else if (h.manual) { kind = "手动"; color = Ui.BLUE; }
            else if (h.pending()) { kind = "◇ 需核对"; color = Ui.AMBER; }
            else { kind = "自动"; color = DIM; }
            rr.kind.setText(kind);
            rr.kind.setTextColor(color);
            rr.kind.setTypeface(Typeface.create("sans-serif", h.pending() && h.keep ? Typeface.BOLD : Typeface.NORMAL));
            String tag = h.pending() ? "需核对" : (h.manual ? "手动标记" : "自动候选");
            rr.row.setContentDescription("第 " + (idx + 1) + " 球，" + spokenTime(h.time) + "，" + tag + "，回看" + (h.keep ? "" : "，已排除"));
            rr.row.setSelected(active);
        }
        updatingRows = false;
    }

    private void onRowToggled(int index, boolean checked) {
        if (index < 0 || index >= events.size()) return;
        Hit hit = events.get(index);
        hit.keep = checked;
        handler.removeCallbacks(hideUndo);
        if (!checked) {
            undoIndex = index;
            reviewUndoText.setText("第 " + (index + 1) + " 球已排除");
            reviewUndoBar.setVisibility(View.VISIBLE);
            handler.postDelayed(hideUndo, 6000);
        } else if (undoIndex == index) {
            undoIndex = -1;
            reviewUndoBar.setVisibility(View.GONE);
        }
        saveDraft();
        refreshReviewRows();
        updateReviewUi();
    }

    private void undoLastExclude() {
        if (undoIndex < 0 || undoIndex >= events.size()) return;
        events.get(undoIndex).keep = true;
        int idx = undoIndex;
        undoIndex = -1;
        reviewUndoBar.setVisibility(View.GONE);
        handler.removeCallbacks(hideUndo);
        saveDraft();
        refreshReviewRows();
        updateReviewUi();
        scrollToReviewRow(idx);
    }

    private void selectAllAction() {
        if (events.isEmpty()) return;
        if (filterMode == 1) {
            boolean anyUnkept = false;
            for (Hit h : events) if (h.pending() && !h.keep) { anyUnkept = true; break; }
            for (Hit h : events) if (h.pending()) h.keep = anyUnkept;
        } else {
            boolean anyUnkept = false;
            for (Hit h : events) if (!h.keep) { anyUnkept = true; break; }
            for (Hit h : events) h.keep = anyUnkept;
        }
        undoIndex = -1;
        reviewUndoBar.setVisibility(View.GONE);
        saveDraft();
        refreshReviewRows();
        updateReviewUi();
    }

    private void scrollToReviewRow(int index) {
        ReviewRow rr = reviewRowsByIndex.get(index);
        if (rr == null || reviewListScroll == null) return;
        final View row = rr.row;
        reviewListScroll.post(() -> reviewListScroll.smoothScrollTo(0, Math.max(0, row.getTop() - dp(this, 6))));
    }

    private void markHitByUser() {
        if (job != null || !hasVideo || currentPage != PAGE_REVIEW) return;
        double t = Math.round(cursorMs / 1000.0 * 1000.0) / 1000.0;
        if (player.isPlaying()) player.pause();
        limitMs = null;
        int close = -1;
        for (int i = 0; i < events.size(); i++) {
            if (Math.abs(events.get(i).time - t) < 0.5) { close = i; break; }
        }
        String message;
        if (close >= 0) {
            Hit h = events.get(close);
            h.keep = true;
            selectedHit = close;
            message = "已保留该球（距离原点不足 0.5 秒，已恢复为保留）";
        } else {
            Hit n = new Hit(t, true, true, "manual");
            events.add(n);
            events.sort((a, b) -> Double.compare(a.time, b.time));
            selectedHit = events.indexOf(n);
            message = "已补记手动进球 · 第 " + (selectedHit + 1) + " 球 · " + precise(t);
        }
        filterMode = 0;
        previewMode = null; previewIndex = -1;
        undoIndex = -1;
        reviewUndoBar.setVisibility(View.GONE);
        saveDraft();
        rebuildReviewRows();
        updateReviewUi();
        scrollToReviewRow(selectedHit);
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private static String precise(double seconds) {
        int tenths = (int) Math.round(Math.max(0, seconds) * 10);
        int whole = tenths / 10, t = tenths % 10;
        return String.format(Locale.US, "%02d:%02d.%d", whole / 60, whole % 60, t);
    }

    private void updateReviewBadge() {
        if (reviewBadge == null) return;
        if (previewIndex >= 0 && previewIndex < events.size() && previewMode != null) {
            Hit h = events.get(previewIndex);
            if ("full".equals(previewMode)) {
                long a = Math.max(0, Math.round(h.time * 1000) - before * 1000L);
                long b = Math.min(durationMs(), Math.round(h.time * 1000) + after * 1000L);
                reviewBadge.setText(String.format(Locale.US, "完整片段 · %d 秒（%s — %s）", Math.max(0, Math.round((b - a) / 1000.0)), clockOf(a), clockOf(b)));
            } else {
                reviewBadge.setText(String.format(Locale.US, "快速回看 · 第 %02d 球", previewIndex + 1));
            }
        } else {
            reviewBadge.setText("原片 · " + stampMs(durationMs()));
        }
    }

    private void updateReviewUi() {
        int m = events.size();
        int kept = keptCount();
        int p = pendingCount();
        if (filterMode == 1 && p == 0) { filterMode = 0; rebuildReviewRows(); }
        reviewFilterAllBtn.setText("全部 " + m);
        reviewFilterPendingBtn.setText("需核对 " + p);
        Ui.styleChip(reviewFilterAllBtn, filterMode == 0, true);
        Ui.styleChip(reviewFilterPendingBtn, filterMode == 1, p > 0 || filterMode == 1);
        reviewFilterAllBtn.setContentDescription("筛选全部 " + m + (filterMode == 0 ? "，已选中" : ""));
        reviewFilterPendingBtn.setContentDescription("筛选需核对 " + p + (filterMode == 1 ? "，已选中" : ""));
        if (filterMode == 1) {
            boolean anyUnkept = false;
            for (Hit h : events) if (h.pending() && !h.keep) { anyUnkept = true; break; }
            reviewSelectBtn.setText(anyUnkept ? "选中此项" : "排除此项");
            reviewSelectBtn.setEnabled(p > 0);
        } else {
            reviewSelectBtn.setText(kept < m ? "全选" : "全不选");
            reviewSelectBtn.setEnabled(m > 0);
        }
        List<double[]> ranges = intervals(events, before, after, durationMs() / 1000.0, true);
        List<Double> keptMarks = new ArrayList<>();
        List<Double> excludedMarks = new ArrayList<>();
        for (Hit h : events) {
            if (h.keep) keptMarks.add(h.time); else excludedMarks.add(h.time);
        }
        Double focusTime = (selectedHit >= 0 && selectedHit < m) ? events.get(selectedHit).time : null;
        reviewTimeline.setRanges(ranges);
        reviewTimeline.setHits(keptMarks, excludedMarks, focusTime);
        reviewTimeline.setDuration(durationMs());
        reviewTrimBtn.setText("前 " + before + " 秒 / 后 " + after + " 秒 ⌄");
        boolean fullSelected = "full".equals(previewMode) && previewIndex == selectedHit;
        reviewSeeFullBtn.setText(fullSelected ? "↺ 快速回看" : "▶ 看完整片段");
        reviewSeeFullBtn.setEnabled(!events.isEmpty());
        if (kept > 0) {
            exportSettingsBtn.setText("导出设置 · 已选 " + kept + " / " + m);
            exportSettingsBtn.setEnabled(job == null);
            exportSettingsBtn.setContentDescription("导出设置，已选 " + kept + " 球，共 " + m + " 球");
        } else {
            exportSettingsBtn.setText("请先勾选进球");
            exportSettingsBtn.setEnabled(false);
            exportSettingsBtn.setContentDescription("请先勾选进球，导出不可用");
        }
        reviewClock.setText(clockOf(cursorMs) + " / " + clockOf(durationMs()));
        updateReviewBadge();
        updatePlayButtons();
        updateDraftButton();
    }

    // ---- thumbnails

    private void loadThumbAsync(String path, double seconds, ImageView target, TextView placeholder, int w, int h) {
        if (target == null) return;
        String key = "t:" + path + "|" + Math.round(seconds * 1000) + "|" + w + "x" + h;
        target.setTag(key);
        Bitmap cached = thumbCache.get(key);
        if (cached != null) {
            target.setImageBitmap(cached);
            if (placeholder != null) placeholder.setVisibility(View.GONE);
            return;
        }
        if (placeholder != null) placeholder.setVisibility(View.VISIBLE);
        thumbExecutor.execute(() -> {
            Bitmap bmp = null;
            MediaMetadataRetriever r = null;
            try {
                r = new MediaMetadataRetriever();
                r.setDataSource(path);
                Bitmap raw = r.getFrameAtTime(Math.max(0, Math.round(seconds * 1_000_000L)),
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (raw != null) {
                    bmp = Bitmap.createScaledBitmap(raw, Math.max(1, w), Math.max(1, h), true);
                    if (bmp != raw) raw.recycle();
                }
            } catch (Throwable ignored) {
            } finally {
                if (r != null) try { r.release(); } catch (Exception ignored) {}
            }
            final Bitmap out = bmp;
            handler.post(() -> {
                if (out == null || target == null || !key.equals(target.getTag())) return;
                if (thumbCache.size() > 80) thumbCache.clear();
                thumbCache.put(key, out);
                target.setImageBitmap(out);
                if (placeholder != null) placeholder.setVisibility(View.GONE);
            });
        });
    }

    // ---- fullscreen preview dialog

    private Dialog fullscreenDialog;

    private void openFullscreenPreview() {
        if (!hasVideo || fullscreenDialog != null) return;
        Dialog dialog = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout box = new FrameLayout(this);
        box.setBackgroundColor(Color.BLACK);
        AspectBox aspect = new AspectBox(this);
        TextureView texture = new TextureView(this);
        aspect.addView(texture, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT);
        box.addView(aspect, alp);
        aspect.setAspect(video.displayWidth(), Math.max(1, video.displayHeight()));
        Button close = button(this, "退出全屏", Ui.STYLE_GHOST);
        close.setTextColor(Color.WHITE);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(WRAP_CONTENT, dp(this, 44));
        clp.gravity = Gravity.TOP | Gravity.END;
        clp.setMargins(0, dp(this, 20), dp(this, 16), 0);
        box.addView(close, clp);
        close.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(box);
        dialog.setCancelable(true);
        dialog.setOnShowListener(d -> {
            Window w = dialog.getWindow();
            if (w != null) w.setLayout(MATCH_PARENT, MATCH_PARENT);
        });
        dialog.setOnDismissListener(d -> {
            fullscreenDialog = null;
            player.setVideoTextureView(reviewTexture);
            applyReviewLayout();
        });
        player.setVideoTextureView(texture);
        fullscreenDialog = dialog;
        dialog.show();
    }

    // ================================================================== detail page logic

    private void openDetail(int hitIndex) {
        if (job != null || !hasVideo) return;
        stopAllAuditions();
        if (player.isPlaying()) player.pause();
        detailHitIndex = (hitIndex >= 0 && hitIndex < events.size()) ? hitIndex : -1;
        detailBefore = before;
        detailAfter = after;
        detailTrialEndMs = -1; detailAutoPauseAtMs = -1; detailTrialPlaying = false;
        detailFramesKey = "";
        if (detailHitIndex >= 0) {
            Hit h = events.get(detailHitIndex);
            detailClipStartMs = Math.max(0, Math.round(h.time * 1000) - detailBefore * 1000L);
            player.setVideoTextureView(detailTexture);
            player.seekTo(detailClipStartMs);
            cursorMs = detailClipStartMs;
            detailAutoPauseAtMs = detailClipStartMs + 70;
            player.play();
        }
        setPage(PAGE_DETAIL);
        refreshDetailUi();
    }

    private void changeDetailTiming(int delta, boolean beforeSide) {
        if (beforeSide) detailBefore = Math.max(1, Math.min(15, detailBefore + delta));
        else detailAfter = Math.max(1, Math.min(10, detailAfter + delta));
        refreshDetailUi();
    }

    private void refreshDetailUi() {
        if (detailBeforeValue == null) return;
        detailBeforeValue.setText(detailBefore + " 秒");
        detailAfterValue.setText(detailAfter + " 秒");
        detailBeforeMinus.setEnabled(detailBefore > 1 && detailBefore > DraftStore.BEFORE_MIN);
        detailBeforePlus.setEnabled(detailBefore < DraftStore.BEFORE_MAX);
        detailAfterMinus.setEnabled(detailAfter > DraftStore.AFTER_MIN);
        detailAfterPlus.setEnabled(detailAfter < DraftStore.AFTER_MAX);
        boolean hasHit = detailHitIndex >= 0 && detailHitIndex < events.size();
        detailPreviewWrap.setVisibility(hasHit ? View.VISIBLE : View.GONE);
        detailTimeRow.setVisibility(hasHit ? View.VISIBLE : View.GONE);
        detailFramesScroll.setVisibility(hasHit ? View.VISIBLE : View.GONE);
        detailTrialBtn.setVisibility(hasHit ? View.VISIBLE : View.GONE);
        if (!hasHit) return;
        Hit h = events.get(detailHitIndex);
        long tMs = Math.round(h.time * 1000);
        long a = Math.max(0, tMs - detailBefore * 1000L);
        long b = Math.min(durationMs(), tMs + detailAfter * 1000L);
        detailClipStartMs = a;
        detailBadge.setText("完整片段 · " + Math.max(0, Math.round((b - a) / 1000.0)) + " 秒");
        detailStartLbl.setText(clockOf(a));
        detailHitLbl.setText(clockOf(tMs) + "  进球");
        detailEndLbl.setText(clockOf(b));
        if (currentPage == PAGE_DETAIL && !detailTrialPlaying && detailAutoPauseAtMs < 0) {
            // keep the displayed frame near the clip start when steppers change while paused
            player.seekTo(a);
            cursorMs = a;
        }
        String key = detailHitIndex + ":" + a + ":" + b;
        if (!key.equals(detailFramesKey)) {
            detailFramesKey = key;
            buildDetailFrames(a, b);
        }
    }

    private void buildDetailFrames(long aMs, long bMs) {
        detailFramesRow.removeAllViews();
        int n = Math.max(3, (int) Math.min(10, Math.round((bMs - aMs) / 1000.0) + 1));
        for (int i = 0; i < n; i++) {
            double sec = (aMs + (bMs - aMs) * (n == 1 ? 0 : i / (double) (n - 1))) / 1000.0;
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            FrameLayout box = new FrameLayout(this);
            box.setBackground(round(0xFF131A1C, dp(this, 6), 0, 0));
            box.setClipToOutline(true);
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(iv, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
            TextView ph = body(stampMs(Math.round(sec * 1000)), 10, DIM, false);
            ph.setGravity(Gravity.CENTER);
            box.addView(ph, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
            cell.addView(box, new LinearLayout.LayoutParams(dp(this, 84), dp(this, 48)));
            TextView tl = body(stampMs(Math.round(sec * 1000)), 10, DIM, false);
            tl.setGravity(Gravity.CENTER);
            tl.setTypeface(Typeface.MONOSPACE);
            cell.addView(tl, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(this, 84), WRAP_CONTENT);
            clp.rightMargin = dp(this, 5);
            detailFramesRow.addView(cell, clp);
            final int idx = i;
            box.setOnClickListener(v -> {
                if (job != null) return;
                player.pause();
                detailTrialPlaying = false; detailTrialEndMs = -1; detailAutoPauseAtMs = -1;
                cursorMs = Math.round(sec * 1000);
                player.seekTo(cursorMs);
            });
            loadThumbAsync(videoFile.getAbsolutePath(), sec, iv, ph, dp(this, 168), dp(this, 96));
        }
    }

    private void startDetailTrial() {
        if (detailHitIndex < 0 || detailHitIndex >= events.size()) return;
        Hit h = events.get(detailHitIndex);
        long tMs = Math.round(h.time * 1000);
        long a = Math.max(0, tMs - detailBefore * 1000L);
        long b = Math.min(durationMs(), tMs + detailAfter * 1000L);
        detailAutoPauseAtMs = -1;
        player.setVideoTextureView(detailTexture);
        player.seekTo(a);
        cursorMs = a;
        detailTrialEndMs = b;
        detailTrialPlaying = true;
        player.play();
    }

    private void applyDetailTiming() {
        if (job != null) return;
        before = detailBefore;
        after = detailAfter;
        if (job == null) saveDraft();
        int hit = detailHitIndex;
        detailTrialEndMs = -1; detailTrialPlaying = false; detailAutoPauseAtMs = -1;
        player.pause();
        player.setVideoTextureView(reviewTexture);
        if (hit >= 0) {
            selectedHit = Math.min(hit, Math.max(0, events.size() - 1));
            previewMode = null; previewIndex = -1; limitMs = null;
            setPage(PAGE_REVIEW);
            applyReviewLayout();
            refreshReviewRows();
            updateReviewUi();
            scrollToReviewRow(selectedHit);
        } else {
            refreshPrepareUi();
            setPage(PAGE_PREPARE);
        }
    }

    private void closeDetailDiscard() {
        if (job != null) return;
        detailTrialEndMs = -1; detailTrialPlaying = false; detailAutoPauseAtMs = -1;
        player.pause();
        int hit = detailHitIndex;
        player.setVideoTextureView(reviewTexture);
        if (hit >= 0) {
            selectedHit = Math.min(hit, Math.max(0, events.size() - 1));
            setPage(PAGE_REVIEW);
            applyReviewLayout();
            refreshReviewRows();
            updateReviewUi();
        } else {
            refreshPrepareUi();
            setPage(PAGE_PREPARE);
        }
    }

    // ================================================================== export page logic

    private List<double[]> currentRanges(boolean sep, int b, int a) {
        return intervals(events, b, a, durationMs() / 1000.0, !sep);
    }

    private List<double[]> exportPieces(boolean sep) {
        List<double[]> out = new ArrayList<>();
        if (sep) {
            List<Hit> sorted = new ArrayList<>(events);
            sorted.sort((x, y) -> Double.compare(x.time, y.time));
            double dur = durationMs() / 1000.0;
            for (Hit h : sorted) {
                if (!h.keep) continue;
                double s = Math.max(0, h.time - before), e = Math.min(dur, h.time + after);
                if (e > s) out.add(new double[]{s, e});
            }
        } else {
            out.addAll(currentRanges(false, before, after));
        }
        return out;
    }

    private String secondsText(double v) {
        if (Math.abs(v - Math.round(v)) < 0.05) return Math.round(v) + " 秒";
        return String.format(Locale.US, "%.1f 秒", v);
    }

    private String describeExportSummary() {
        List<double[]> pieces = exportPieces(separate);
        int count = separate ? pieces.size() : (pieces.isEmpty() ? 0 : 1);
        if (count == 0) return "尚未选择进球";
        double total = 0;
        double min = Double.MAX_VALUE, max = 0;
        for (double[] r : pieces) { double d = r[1] - r[0]; total += d; min = Math.min(min, d); max = Math.max(max, d); }
        String dur = separate
                ? (Math.abs(max - min) < 0.05 ? "每球 " + secondsText(min) : "每球 " + secondsText(min) + "–" + secondsText(max))
                : AudioSettings.fmt(total);
        switch (exportFormat) {
            case FORMAT_WEBP: return count + " 份 WebP 动图 · " + dur;
            case FORMAT_MOTION: return count + " 张 Motion Photo · " + (separate ? dur : secondsText(total)) + " · 待检查";
            case FORMAT_LIVE: return count + " 组 Live Photo · 共 " + (count * 2) + " 个文件 · " + (separate ? dur : secondsText(total)) + " · 待检查";
            default: return count + " 个 MP4 视频 · " + dur;
        }
    }

    private String exportModeMessage() {
        boolean photo = FORMAT_MOTION.equals(exportFormat) || FORMAT_LIVE.equals(exportFormat);
        if (photo && separate) return "检查单球时长、封面与目标相册。";
        if (photo) return "整段可能过长，可改为每球单独。";
        if (separate) return "每球保留完整动作，重叠画面会重复。";
        return "重叠片段连在一起，按时间顺序播放。";
    }

    private void openExportPage() {
        if (job != null || keptCount() == 0) return;
        stopAllAuditions();
        if (player.isPlaying()) player.pause();
        saveDraft();
        refreshExportUi();
        setPage(PAGE_EXPORT);
    }

    private void refreshExportUi() {
        if (exportSummary == null) return;
        for (int i = 0; i < 4; i++) {
            boolean sel = exportFormatKeys[i].equals(exportFormat);
            FormatCard c = exportCards[i];
            c.root.setBackground(sel ? round(0xFF26311F, dp(this, 11), dp(this, 1), 0xFF6F8B3D)
                    : round(PANEL_2, dp(this, 11), dp(this, 1), LINE));
            c.title.setTextColor(sel ? LIME : TEXT);
            c.sub.setTextColor(sel ? 0xFFB9CFA0 : DIM);
            c.icon.setColor(sel ? LIME : DIM);
            c.check.setVisibility(sel ? View.VISIBLE : View.INVISIBLE);
            c.root.setContentDescription(exportCards[i].title.getText() + "，" + exportCards[i].sub.getText() + (sel ? "，已选中" : ""));
        }
        styleSegment(exportModeMergedBtn, !separate);
        styleSegment(exportModeSeparateBtn, separate);
        exportMsg.setText(exportModeMessage());
        boolean audioFormat = !FORMAT_WEBP.equals(exportFormat);
        if (audioFormat) {
            String summary = AudioSettings.summary(audio, video != null && video.hasAudio());
            int color = DIM;
            if (!AudioSettings.MODE_ORIGINAL.equals(audio.mode)) {
                if (audio.file == null) { summary = "请选择音频"; color = Ui.AMBER; }
                else if (!new File(audio.file).isFile()) { summary = "音频文件缺失 · 请重新选择"; color = Ui.AMBER; }
            }
            exportSoundTitle.setText("声音");
            exportSoundSummary.setText(summary);
            exportSoundSummary.setTextColor(color);
            exportSoundIcon.setGlyph(GlyphView.SOUND);
            exportSoundIcon.setColor(TEXT);
            exportSoundChevron.setVisibility(View.VISIBLE);
            exportSoundRow.setContentDescription("声音，" + summary + "，点击打开声音设置");
        } else {
            exportSoundTitle.setText("WebP 动图始终无声");
            exportSoundSummary.setText("不支持音频 · 切回有声格式恢复");
            exportSoundSummary.setTextColor(DIM);
            exportSoundIcon.setGlyph(GlyphView.MUTE);
            exportSoundIcon.setColor(DIM);
            exportSoundChevron.setVisibility(View.GONE);
            exportSoundRow.setContentDescription("WebP 动图始终无声，不支持自定义音频，切回有声格式可恢复本次设置");
        }
        exportSummary.setText(describeExportSummary());
        String target = FORMAT_MP4.equals(exportFormat) ? "Movies / 篮刻"
                : FORMAT_LIVE.equals(exportFormat) ? "DCIM / 篮刻" : "Pictures / 篮刻";
        exportTarget.setText("保存位置：手机存储 / " + target);
        int kept = keptCount();
        boolean photo = FORMAT_MOTION.equals(exportFormat) || FORMAT_LIVE.equals(exportFormat);
        if (kept == 0) {
            exportGoBtn.setText("请先选择进球");
            exportGoBtn.setEnabled(false);
        } else if (photo) {
            exportGoBtn.setText("检查照片兼容性");
            exportGoBtn.setEnabled(job == null);
            exportGoBtn.setContentDescription("检查照片兼容性");
        } else {
            int count = separate ? exportPieces(true).size() : 1;
            exportGoBtn.setText("保存到相册 · " + count + " 个");
            exportGoBtn.setEnabled(job == null);
            exportGoBtn.setContentDescription("保存到相册，" + count + " 个");
        }
    }

    private void exportGoClicked() {
        if (job != null || keptCount() == 0) return;
        if (FORMAT_MOTION.equals(exportFormat) || FORMAT_LIVE.equals(exportFormat)) {
            openPhotoPage();
            return;
        }
        ExportRequest req = new ExportRequest();
        req.format = exportFormat;
        req.separate = separate;
        req.audio = audio.normalized();
        req.ranges = exportPieces(separate);
        req.coversMs = null;
        req.stem = displayName.contains(".") ? displayName.substring(0, displayName.lastIndexOf('.')) : displayName;
        if (req.ranges.isEmpty()) return;
        startExportRequest(req);
    }

    private String audioProblem(ExportRequest req) {
        AudioSettings cfg = req.audio == null ? null : req.audio.normalized();
        if (cfg == null || AudioSettings.MODE_ORIGINAL.equals(cfg.mode)) return null;
        if (cfg.file == null || !new File(cfg.file).isFile()) return "音频文件不存在，请重新选择或改用原声。";
        if (cfg.duration <= 0) cfg.duration = AudioStore.durationSeconds(cfg.file);
        if (cfg.duration <= 0) return "音频无法解码，请重新选择或改用原声。";
        double end = cfg.end > 0 ? Math.min(cfg.end, cfg.duration) : cfg.duration;
        if (cfg.start >= end - 0.02) return "音频起点超出可用音频，请重新选择或改用原声。";
        return null;
    }

    private void showAudioProblemDialog(ExportRequest req, String problem) {
        stopAllAuditions();
        new AlertDialog.Builder(this)
                .setTitle("自定义音频不可用")
                .setMessage(problem + "\n\n不会自动降级：请重新选择音频，或明确改用原声。")
                .setPositiveButton("重新选择音频", (d, w) -> {
                    if (PAGE_SOUND != currentPage) openSoundPage();
                })
                .setNeutralButton("改用原声", (d, w) -> {
                    AudioSettings fixed = (req.audio == null ? AudioSettings.defaults() : req.audio.copy()).normalized();
                    fixed.mode = AudioSettings.MODE_ORIGINAL;
                    fixed.loop = false;
                    audio = fixed;
                    req.audio = fixed;
                    saveDraft();
                    refreshExportUi();
                    startExportRequest(req);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startExportRequest(ExportRequest req) {
        if (job != null) return;
        stopAllAuditions();
        String problem = audioProblem(req);
        if (problem != null) {
            showAudioProblemDialog(req, problem);
            return;
        }
        lastExportRequest = req;
        final int jobId = ++jobSeq;
        final Job thisJob = new Job(jobId, "export", currentPage);
        thisJob.began = System.currentTimeMillis();
        thisJob.lastUpdate = thisJob.began;
        thisJob.request = req;
        job = thisJob;
        showResultProgress(jobId, req);
        if (FORMAT_WEBP.equals(req.format)) {
            WebpExporter.Listener listener = new WebpExporter.Listener() {
                @Override public void onProgress(int percent, String message) { handler.post(() -> onExportProgress(jobId, percent, message)); }
                @Override public void onSuccess(List<Uri> outputs, String description, int count) { handler.post(() -> onExportSuccess(jobId, req, outputs, description, count)); }
                @Override public void onError(String message) { handler.post(() -> onExportError(jobId, req, message)); }
                @Override public void onCancelled() { handler.post(() -> onExportCancelled(jobId, req)); }
            };
            webpExporter = new WebpExporter(this, videoFile, video, req.stem, req.ranges, req.separate, listener);
            webpExporter.start();
        } else {
            Exporter.Mode mode = FORMAT_LIVE.equals(req.format) ? Exporter.Mode.LIVE_PHOTO
                    : FORMAT_MOTION.equals(req.format) ? Exporter.Mode.MOTION_PHOTO : Exporter.Mode.VIDEO;
            Exporter.Listener listener = new Exporter.Listener() {
                @Override public void onProgress(int percent, String message) { handler.post(() -> onExportProgress(jobId, percent, message)); }
                @Override public void onSuccess(List<Uri> outputs, String description, int count) { handler.post(() -> onExportSuccess(jobId, req, outputs, description, count)); }
                @Override public void onError(String message) { handler.post(() -> onExportError(jobId, req, message)); }
                @Override public void onCancelled() { handler.post(() -> onExportCancelled(jobId, req)); }
            };
            Exporter ex = new Exporter(this, Uri.fromFile(videoFile), req.stem, req.ranges, req.separate,
                    durationMs(), mode, req.audio, req.coversMs, video != null && video.hasAudio(), listener);
            exporter = ex;
            ex.start();
        }
    }

    // ---- result dialog

    private void showResultProgress(int jobId, ExportRequest req) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(this, 22), dp(this, 18), dp(this, 22), dp(this, 14));
        box.setBackgroundColor(0xFF1B2023);
        resultTitle = body("正在导出…", 20, TEXT, true);
        box.addView(resultTitle);
        resultSub = body("", 13, DIM, false);
        resultSub.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        sp.topMargin = dp(this, 6);
        box.addView(resultSub, sp);
        resultBar = new LimeProgress(this);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(MATCH_PARENT, dp(this, 8));
        bp.topMargin = dp(this, 12);
        box.addView(resultBar, bp);
        resultDetail = body("", 12, DIM, false);
        resultDetail.setLineSpacing(0, 1.25f);
        resultDetail.setVisibility(View.GONE);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        dlp.topMargin = dp(this, 10);
        box.addView(resultDetail, dlp);
        resultNotes = body("", 12, DIM, false);
        resultNotes.setLineSpacing(0, 1.25f);
        resultNotes.setVisibility(View.GONE);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        np.topMargin = dp(this, 10);
        box.addView(resultNotes, np);
        resultButtons = new LinearLayout(this);
        resultButtons.setOrientation(LinearLayout.HORIZONTAL);
        resultButtons.setGravity(Gravity.CENTER_VERTICAL);
        resultButtons.setPadding(0, dp(this, 12), 0, 0);
        Button cancel = button(this, "取消导出", Ui.STYLE_GHOST);
        cancel.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 44), 1f));
        cancel.setOnClickListener(v -> requestCancelJob());
        resultButtons.addView(cancel);
        resultButtons.addView(space(this));
        box.addView(resultButtons, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
        AlertDialog.Builder b = new AlertDialog.Builder(this);
        b.setView(box);
        b.setCancelable(false);
        resultDialog = b.create();
        resultDialog.show();
    }

    private String resultItemName(ExportRequest req) {
        if (req.separate) return "进球-001" + ("mp4".equals(req.format) ? ".mp4" : "webp".equals(req.format) ? ".webp"
                : "motion".equals(req.format) ? "MP.jpg" : ".jpg");
        switch (req.format) {
            case FORMAT_WEBP: return req.stem + "-集锦.webp";
            case FORMAT_MOTION: return req.stem + "-集锦MP.jpg";
            case FORMAT_LIVE: return req.stem + "-集锦.jpg + .mov";
            default: return req.stem + "-集锦.mp4";
        }
    }

    private void onExportProgress(int jobId, int percent, String message) {
        if (job == null || job.id != jobId || resultDialog == null) return;
        job.lastUpdate = System.currentTimeMillis();
        int shown = Math.max(0, Math.min(99, percent));
        if (resultBar != null) resultBar.setPercent(shown);
        if (resultTitle != null) resultTitle.setText("正在导出…");
        if (resultSub != null) {
            String m = message == null ? "" : message;
            String name = resultItemName(job.request);
            if (m.startsWith("正在导出第") || m.startsWith("正在生成第") || m.startsWith("正在封装")) {
                resultTitle.setText(m);
                resultSub.setText(name);
            } else if (!m.isEmpty()) {
                resultSub.setText(m + "　·　" + name);
            } else {
                resultSub.setText(name);
            }
        }
    }

    private void clearResultState() {
        job = null;
        exporter = null;
        webpExporter = null;
        handler.removeCallbacks(elapsedTicker);
    }

    private void resultButtonsClear() {
        if (resultButtons == null) return;
        resultButtons.removeAllViews();
        resultButtons.setVisibility(View.VISIBLE);
    }

    private void addResultButton(String label, int style, View.OnClickListener click, float weight) {
        Button b = button(this, label, style);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(this, 46), weight);
        lp.leftMargin = dp(this, 8);
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        resultButtons.addView(b);
    }

    private String formatTitle(String format) {
        if (FORMAT_WEBP.equals(format)) return "WebP 动图";
        if (FORMAT_MOTION.equals(format)) return "Motion Photo";
        if (FORMAT_LIVE.equals(format)) return "Live Photo";
        return "视频";
    }

    private void onExportSuccess(int jobId, ExportRequest req, List<Uri> outputs, String description, int count) {
        if (job == null || job.id != jobId) return;
        clearResultState();
        if (resultBar != null) resultBar.setPercent(100);
        if (resultDialog == null) return;
        String unit = "mp4".equals(req.format) ? "个视频" : "webp".equals(req.format) ? "份 WebP 动图"
                : "motion".equals(req.format) ? "张 Motion Photo" : "组 Live Photo";
        resultTitle.setText("已保存 " + count + " " + unit);
        StringBuilder sub = new StringBuilder();
        if (description != null && !description.isEmpty()) sub.append(description);
        if (req.separate) sub.append("\n共 ").append(count).append(" 个文件");
        resultSub.setText(sub.toString());
        resultDetail.setVisibility(View.GONE);
        resultNotes.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        resultNotes.setTextColor(DIM);
        StringBuilder notes = new StringBuilder();
        if (FORMAT_LIVE.equals(req.format)) {
            notes.append("配对资源已生成（相册识别未验证）：同名 JPG + MOV 必须一起导入 iPhone 相册。");
        } else if (FORMAT_MOTION.equals(req.format)) {
            notes.append("动态照片已生成（相册识别未验证）：请保留 *MP.jpg 原件，在 Android 相册打开并开启声音验证。");
        } else if (FORMAT_WEBP.equals(req.format)) {
            notes.append("WebP 动图为无声循环图片，不包含音轨。");
        }
        if (req.audio != null && !AudioSettings.MODE_ORIGINAL.equals(req.audio.mode)) {
            if (notes.length() > 0) notes.append("\n");
            String modeText = AudioSettings.MODE_MIX.equals(req.audio.mode) ? "与原声混合" : "替换原声 / 添加音频";
            notes.append("已写入自定义音频（").append(modeText).append("）：")
                    .append(req.audio.file == null ? "" : new File(req.audio.file).getName());
            if (AudioSettings.MODE_MIX.equals(req.audio.mode) && video != null && !video.hasAudio()) notes.append("；原片无声，仅写入导入音频。");
        }
        if (FORMAT_MOTION.equals(req.format) || FORMAT_LIVE.equals(req.format)) {
            if (notes.length() > 0) notes.append("\n");
            notes.append("发朋友圈前检查：在目标相册打开并开启声音 → 从朋友圈选择原件查看动态标识与预览 → 若只显示静态或无声，先核对相册与传输是否保留原件，仍不支持可保留照片并另存 MP4。是否发布由你决定。");
        }
        resultNotes.setText(notes.toString());
        resultNotes.setVisibility(notes.length() > 0 ? View.VISIBLE : View.GONE);
        resultButtonsClear();
        final List<Uri> uris = outputs == null ? new ArrayList<>() : outputs;
        final String fmt = req.format;
        addResultButton("完成", Ui.STYLE_GHOST, v -> resultDialog.dismiss(), 1f);
        addResultButton("查看", Ui.STYLE_PRIMARY, v -> {
            resultDialog.dismiss();
            if (!uris.isEmpty()) openExported(uris.get(0), fmt);
        }, 1f);
    }

    private void onExportError(int jobId, ExportRequest req, String message) {
        if (job == null || job.id != jobId) return;
        clearResultState();
        if (resultDialog == null) return;
        resultTitle.setText("导出没有完成");
        resultSub.setText(message);
        resultDetail.setVisibility(View.GONE);
        resultNotes.setText("已写入但未发布的临时文件已清理；未开始的片段不会导出。");
        resultNotes.setTextColor(Ui.AMBER);
        resultNotes.setVisibility(View.VISIBLE);
        resultButtonsClear();
        addResultButton("返回导出设置", Ui.STYLE_GHOST, v -> resultDialog.dismiss(), 1f);
        addResultButton("重试", Ui.STYLE_PRIMARY, v -> {
            resultDialog.dismiss();
            startExportRequest(req);
        }, 1f);
    }

    private void onExportCancelled(int jobId, ExportRequest req) {
        if (job == null || job.id != jobId) return;
        clearResultState();
        if (resultDialog == null) return;
        resultTitle.setText("已取消导出");
        resultSub.setText("本次导出已停止，未发布的临时文件已清理，没有保存新文件。");
        resultNotes.setVisibility(View.GONE);
        resultButtonsClear();
        addResultButton("关闭", Ui.STYLE_PRIMARY, v -> resultDialog.dismiss(), 1f);
    }

    private void openExported(Uri uri, String format) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, format != null && ("live".equals(format) || "motion".equals(format)) ? "image/jpeg"
                    : ("webp".equals(format) ? "image/webp" : "video/mp4"));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            String path = uri == null ? "" : uri.toString();
            Toast.makeText(this, "没有可用的查看器，文件已保存在相册：" + path, Toast.LENGTH_LONG).show();
        }
    }

    // ================================================================== sound page logic

    private String soundKey() {
        if (soundDraft == null) return "";
        List<double[]> merged = currentRanges(false, before, after);
        List<double[]> per = new ArrayList<>();
        for (double[] r : currentRanges(true, before, after)) per.add(r);
        StringBuilder sb = new StringBuilder(soundDraft.normalized().toJson().toString());
        sb.append("|").append(separate).append("|").append(before).append("|").append(after);
        for (double[] r : merged) sb.append(String.format(Locale.US, "|m%.2f-%.2f", r[0], r[1]));
        for (double[] r : per) sb.append(String.format(Locale.US, "|p%.2f-%.2f", r[0], r[1]));
        return DraftStore.sha256(sb.toString()).substring(0, 16);
    }

    private void openSoundPage() {
        if (job != null) return;
        stopAllAuditions();
        if (player.isPlaying()) player.pause();
        soundDraft = audio.copy().normalized();
        soundAuditionKey = null;
        soundEverAuditioned = false;
        soundPeaks = new float[0];
        soundPeaksPath = null;
        soundDuration = 0.0;
        if (soundDraft.file != null && new File(soundDraft.file).isFile()) {
            soundPeaksPath = soundDraft.file;
            soundDuration = soundDraft.duration > 0 ? soundDraft.duration : AudioStore.durationSeconds(soundDraft.file);
            float[] cached = peakCache.get(soundDraft.file);
            if (cached != null) soundPeaks = cached;
            else if (soundDuration > 0) soundPeaks = AudioStore.peaks(soundDraft.file, 96);
            if (soundDuration > 0) soundDraft.duration = soundDuration;
        }
        setPage(PAGE_SOUND);
        refreshSoundUi();
    }

    private void changeSoundMode(String mode) {
        if (soundDraft == null) return;
        stopAllAuditions();
        if (AudioSettings.MODE_ORIGINAL.equals(mode)) {
            soundDraft.mode = AudioSettings.MODE_ORIGINAL;
            soundDraft.loop = false;
            soundError.setVisibility(View.GONE);
            refreshSoundUi();
            return;
        }
        boolean valid = soundDraft.file != null && new File(soundDraft.file).isFile() && soundDuration > 0;
        if (!valid) {
            pendingAudioMode = mode;
            launchAudioPicker();
            return;
        }
        soundDraft.mode = mode;
        soundError.setVisibility(View.GONE);
        refreshSoundUi();
    }

    private void pickAudioForChange() {
        if (soundDraft == null || AudioSettings.MODE_ORIGINAL.equals(soundDraft.mode)) return;
        pendingAudioMode = soundDraft.mode;
        launchAudioPicker();
    }

    private void launchAudioPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQ_PICK_AUDIO);
        } catch (ActivityNotFoundException e) {
            pendingAudioMode = null;
            Toast.makeText(this, "没有找到可用的音频选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void handleAudioPicked(Uri uri) {
        if (soundDraft == null) return;
        final String mode = pendingAudioMode;
        pendingAudioMode = null;
        final int jobId = ++jobSeq;
        final Job audioJob = new Job(jobId, "audio", currentPage);
        audioJob.began = System.currentTimeMillis();
        toast("正在读取音频…");
        Thread t = new Thread(() -> {
            try {
                String name = AudioStore.queryName(getApplicationContext(), uri);
                File copy = AudioStore.copyToPrivate(getApplicationContext(), uri, name);
                double dur = AudioStore.durationSeconds(copy.getAbsolutePath());
                if (!(dur > 0)) throw new IOException("音频无法解码，请重新选择或改用原声。");
                float[] peaks = AudioStore.peaks(copy.getAbsolutePath(), 96);
                handler.post(() -> {
                    if (soundDraft == null || currentPage != PAGE_SOUND) return;
                    peakCache.put(copy.getAbsolutePath(), peaks);
                    soundDraft.file = copy.getAbsolutePath();
                    soundDraft.duration = dur;
                    soundDraft.start = Math.max(0, Math.min(soundDraft.start, Math.max(0, dur - 0.2)));
                    soundDraft.end = -1.0;
                    if (mode != null) soundDraft.mode = mode;
                    soundPeaks = peaks;
                    soundPeaksPath = copy.getAbsolutePath();
                    soundDuration = dur;
                    soundError.setVisibility(View.GONE);
                    refreshSoundUi();
                });
            } catch (Exception e) {
                Log.w(TAG, "audio import failed", e);
                final String msg = e.getMessage() == null ? "无法读取音频，请重新选择或改用原声。" : e.getMessage();
                handler.post(() -> {
                    if (soundDraft == null || currentPage != PAGE_SOUND) return;
                    soundError.setText(msg);
                    soundError.setVisibility(View.VISIBLE);
                    refreshSoundUi();
                });
            }
        }, "hoopcut-audio-import");
        audioJob.thread = t;
        t.start();
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show();
    }

    private double[] soundAuditionPiece() {
        // returns {perHitFlag, sourceStart, duration} for the first current export piece
        if (separate) {
            List<double[]> per = currentRanges(true, before, after);
            if (!per.isEmpty()) return new double[]{1, per.get(0)[0], per.get(0)[1] - per.get(0)[0]};
        }
        List<double[]> merged = currentRanges(false, before, after);
        if (merged.isEmpty()) return new double[]{0, 0, 0};
        double total = 0;
        for (double[] r : merged) total += r[1] - r[0];
        return new double[]{0, merged.get(0)[0], total};
    }

    private void refreshSoundUi() {
        if (soundDraft == null || soundModeButtons == null) return;
        updatingSound = true;
        try {
            AudioSettings cfg = soundDraft.normalized();
            boolean valid = soundPeaksPath != null && new File(soundPeaksPath).isFile() && soundDuration > 0;
            boolean hasOrig = video != null && video.hasAudio();
            boolean sep = separate;
            String mode = cfg.mode;
            soundSubtitle.setText("自定义配音　/　" + (sep ? "每球单独示例" : "合成集锦示例") + "　·　" + (hasOrig ? "原片有声" : "原片无声"));
            for (int i = 0; i < 3; i++) {
                String m = i == 0 ? AudioSettings.MODE_ORIGINAL : (i == 1 ? AudioSettings.MODE_MIX : AudioSettings.MODE_REPLACE);
                styleSegment(soundModeButtons[i], m.equals(mode));
                if (i == 0 && !hasOrig) soundModeButtons[i].setText("保持无声");
            }
            if (valid) {
                soundFileName.setText(new File(cfg.file).getName());
                soundFileDur.setText(AudioSettings.fmt(soundDuration));
                soundFileDur.setVisibility(View.VISIBLE);
            } else {
                soundFileName.setText(cfg.file == null ? "尚未选择音频" : "音频文件不可用");
                soundFileDur.setVisibility(View.GONE);
            }
            soundChangeBtn.setEnabled(!AudioSettings.MODE_ORIGINAL.equals(mode));
            soundChangeBtn.setText(valid && !AudioSettings.MODE_ORIGINAL.equals(mode) ? "更换音频" : "选择音频");
            soundChangeBtn.setContentDescription(AudioSettings.MODE_ORIGINAL.equals(mode)
                    ? "选择混合或替换原声后选择本地音频" : "更换音频");

            styleSegment(soundKindMusicBtn, AudioSettings.KIND_MUSIC.equals(cfg.kind));
            styleSegment(soundKindVoiceBtn, AudioSettings.KIND_VOICE.equals(cfg.kind));
            boolean sourceSync = sep && AudioSettings.SYNC_SOURCE.equals(cfg.perHitSync);
            boolean loopOk = !AudioSettings.MODE_ORIGINAL.equals(mode) && valid && AudioSettings.KIND_MUSIC.equals(cfg.kind) && !sourceSync;
            if (!loopOk) cfg.loop = false;
            if (!loopOk) soundDraft.loop = false;
            Ui.styleChip(soundLoopChip, cfg.loop, loopOk);
            soundLoopChip.setEnabled(loopOk);
            soundLoopChip.setContentDescription(AudioSettings.KIND_VOICE.equals(cfg.kind) ? "循环音频，解说不会循环"
                    : sourceSync ? "循环音频，按原片同步时不会循环" : "循环音频" + (cfg.loop ? "，已开启" : "，未开启"));
            Ui.styleChip(soundFadeChip, cfg.fadeOut, !AudioSettings.MODE_ORIGINAL.equals(mode) && valid);
            soundFadeChip.setEnabled(!AudioSettings.MODE_ORIGINAL.equals(mode) && valid);
            soundLoopHint.setText(AudioSettings.KIND_VOICE.equals(cfg.kind) ? "解说不会循环" : (sourceSync ? "按原片同步不循环" : "仅配乐可循环"));

            soundPerHitWrap.setVisibility(sep ? View.VISIBLE : View.GONE);
            styleSegment(soundSyncRestartBtn, !sourceSync);
            styleSegment(soundSyncSourceBtn, sourceSync);
            soundSyncAlignRow.setVisibility(sourceSync ? View.VISIBLE : View.GONE);
            soundSyncValue.setText(AudioSettings.fmt(cfg.syncSource));
            soundSyncMinus.setEnabled(sourceSync && !AudioSettings.MODE_ORIGINAL.equals(mode) && cfg.syncSource > 0);
            soundSyncPlus.setEnabled(sourceSync && !AudioSettings.MODE_ORIGINAL.equals(mode) && cfg.syncSource < durationMs() / 1000.0);
            soundAlignTo.setText(valid ? "↔ 音频起点 " + AudioSettings.fmt(cfg.start) : "↔ 音频起点 —");

            boolean origOk = AudioSettings.MODE_MIX.equals(mode) && valid && hasOrig;
            boolean impOk = !AudioSettings.MODE_ORIGINAL.equals(mode) && valid;
            soundOrigSeek.setEnabled(origOk);
            soundImpSeek.setEnabled(impOk);
            soundOrigSeek.setProgress(cfg.originalVolume);
            soundImpSeek.setProgress(cfg.audioVolume);
            soundOrigValue.setText(hasOrig ? cfg.originalVolume + "%" : "原片无声");
            soundImpValue.setText(cfg.audioVolume + "%");

            AudioSettings.Plan plan = null;
            String error = "";
            double[] piece = soundAuditionPiece();
            boolean perHit = piece[0] > 0.5;
            double pieceDur = piece[2];
            if (AudioSettings.MODE_ORIGINAL.equals(mode)) {
                soundWave.setState(new float[0], 0.01, 0, 0, 0, 0, false);
                soundStartLabel.setText("音频起点 —");
                soundUsageLabel.setText("使用 —（仅原声）");
                soundWave.setEnabled(false);
                soundMinusSec.setEnabled(false); soundPlusSec.setEnabled(false);
            } else if (valid && pieceDur > 0) {
                double end = cfg.end > 0 ? Math.min(cfg.end, soundDuration) : soundDuration;
                if (cfg.start >= end - 0.02) error = "音频起点超出可用音频，请调整音频起点。";
                else {
                    try {
                        plan = AudioSettings.planPiece(cfg, perHit, piece[1], pieceDur, soundDuration, hasOrig);
                    } catch (AudioSettings.AudioException e) {
                        error = e.getMessage();
                    }
                }
                if (plan != null) {
                    double available = end - cfg.start;
                    boolean looped = plan.looped;
                    double selLen = (sep && sourceSync) ? available : (looped ? available : Math.min(available, pieceDur));
                    double useLen = (sep && sourceSync) ? plan.take : plan.take;
                    double fade = (sep && sourceSync) ? 0.0 : plan.fade;
                    soundWave.setState(soundPeaks, soundDuration, cfg.start, selLen, useLen, fade, looped);
                    soundStartLabel.setText("音频起点 " + AudioSettings.fmt(cfg.start));
                    String tail = looped ? "循环选定范围" : ((sep && sourceSync) ? "按原片同步取音" : (cfg.fadeOut ? "结尾淡出" : "结尾不淡出"));
                    soundUsageLabel.setText("使用 " + AudioSettings.fmt(plan.take) + " · " + tail);
                    soundWave.setEnabled(true);
                    soundMinusSec.setEnabled(true); soundPlusSec.setEnabled(true);
                } else {
                    soundWave.setState(valid ? soundPeaks : new float[0], Math.max(0.01, soundDuration), cfg.start, 0, 0, 0, false);
                    soundStartLabel.setText(valid ? "音频起点 " + AudioSettings.fmt(cfg.start) : "音频起点 —");
                    soundUsageLabel.setText("使用 —");
                }
            } else {
                soundWave.setState(new float[0], 0.01, 0, 0, 0, 0, false);
                soundStartLabel.setText("音频起点 —");
                soundUsageLabel.setText("使用 —");
                soundWave.setEnabled(false);
                soundMinusSec.setEnabled(false); soundPlusSec.setEnabled(false);
            }

            // notes + error
            java.util.ArrayList<String> notes = new java.util.ArrayList<>();
            if (AudioSettings.MODE_ORIGINAL.equals(mode)) {
                notes.add("默认仅原声。需要自己的配乐或解说时，选择「与原声混合」或「替换原声」并选择本地音频文件；不请求麦克风。");
            } else if (!valid) {
                notes.add("请选择可用的本地音频文件；取消选择不会改变原有方案。");
            } else {
                if (!error.isEmpty()) notes.add(error);
                notes.addAll(AudioSettings.notes(cfg, sep ? currentRanges(true, before, after) : currentRanges(false, before, after),
                        sep, soundDuration, hasOrig));
                if (!sep) notes.add("合成集锦只铺一次：与成片 00:00 对齐，配乐跨镜头连续，只有原声跟随片段过渡。");
                else notes.add("每球单独导出各自处理；重叠画面会各自取音。");
            }
            StringBuilder nb = new StringBuilder();
            for (String n : notes) { if (nb.length() > 0) nb.append("\n"); nb.append("· ").append(n); }
            soundNotes.setText(nb.toString());
            if (error.isEmpty() && soundError.getVisibility() == View.VISIBLE && valid) soundError.setVisibility(View.GONE);
            if (!error.isEmpty()) {
                soundError.setText(error);
                soundError.setVisibility(View.VISIBLE);
            }
            boolean applyCovered = plan != null && error.isEmpty();
            if (!applyCovered && sep && sourceSync && valid) {
                for (double[] r : currentRanges(true, before, after)) {
                    try {
                        AudioSettings.planPiece(cfg, true, r[0], r[1] - r[0], soundDuration, hasOrig);
                        applyCovered = true;
                        break;
                    } catch (AudioSettings.AudioException ignored) {}
                }
            }
            soundApplyBtn.setEnabled(AudioSettings.MODE_ORIGINAL.equals(mode) || (valid && applyCovered));
            soundApplyBtn.setContentDescription("应用并返回");
            soundKindTitle = null;
            updateSoundAuditionStatus();
            soundAuditionBtn.setText(soundTrialPlaying ? "■ 停止试听" : "▶ 试听合成效果");
        } finally {
            updatingSound = false;
        }
    }

    private void updateSoundAuditionStatus() {
        if (soundStatus == null || soundDraft == null) return;
        if (soundTrialPlaying) {
            soundStatus.setText("正在试听（按当前裁切与增益，含原声与导入音频）");
            soundStatus.setTextColor(LIME);
        } else {
            String key = soundKey();
            if (key.equals(soundAuditionKey)) {
                soundStatus.setText("已试听当前设置");
                soundStatus.setTextColor(DIM);
            } else if (soundEverAuditioned) {
                soundStatus.setText("设置已变化 · 请重新试听");
                soundStatus.setTextColor(Ui.AMBER);
            } else {
                soundStatus.setText("建议先试听再应用");
                soundStatus.setTextColor(DIM);
            }
        }
    }

    private void nudgeSoundStart(double delta) {
        if (soundDraft == null || soundDuration <= 0) return;
        stopAllAuditions();
        double limit = Math.max(0, soundDuration - 0.2);
        soundDraft.start = Math.round(Math.min(limit, Math.max(0, soundDraft.start + delta)) * 10.0) / 10.0;
        soundError.setVisibility(View.GONE);
        refreshSoundUi();
    }

    private void nudgeSyncSource(int delta) {
        if (soundDraft == null) return;
        stopAllAuditions();
        double limit = durationMs() / 1000.0;
        soundDraft.syncSource = Math.max(0, Math.min(limit, soundDraft.syncSource + delta));
        refreshSoundUi();
    }

    private void stopAllAuditions() {
        boolean was = soundTrialPlaying || photoAuditionPlaying;
        soundTrialPlaying = false;
        photoAuditionPlaying = false;
        auditionEndAtMs = 0;
        try {
            if (player != null) {
                player.setVolume(1f);
                if (currentPage == PAGE_SOUND || currentPage == PAGE_PHOTO || was) player.pause();
            }
        } catch (Exception ignored) {}
        try { if (auditionPlayer != null) auditionPlayer.pause(); } catch (Exception ignored) {}
        if (soundStatus != null && soundDraft != null) updateSoundAuditionStatus();
        if (photoAuditionStatus != null) {
            photoAuditionStatus.setText("试听按当前照片范围与声音设置生成，不写入文件。");
            photoAuditionStatus.setTextColor(DIM);
            if (photoAuditionBtn != null) photoAuditionBtn.setText("▶ 试听动态");
        }
        if (soundAuditionBtn != null) soundAuditionBtn.setText("▶ 试听合成效果");
    }

    private void toggleSoundAudition() {
        if (soundTrialPlaying) { stopAllAuditions(); return; }
        if (soundDraft == null) return;
        AudioSettings cfg = soundDraft.normalized();
        boolean hasOrig = video != null && video.hasAudio();
        if (!AudioSettings.MODE_ORIGINAL.equals(cfg.mode)) {
            if (soundPeaksPath == null || !new File(soundPeaksPath).isFile()) {
                soundError.setText("请先选择可用的音频文件，或切回「仅原声」。");
                soundError.setVisibility(View.VISIBLE);
                updateSoundAuditionStatus();
                return;
            }
        }
        if (AudioSettings.MODE_ORIGINAL.equals(cfg.mode) && !hasOrig) {
            soundError.setText("原片没有声音可试听；选择导入音频后可以试听合成效果。");
            soundError.setVisibility(View.VISIBLE);
            return;
        }
        if (durationMs() <= 0) return;
        double[] piece = soundAuditionPiece();
        if (piece[2] <= 0) return;
        AudioSettings.Plan plan = null;
        if (!AudioSettings.MODE_ORIGINAL.equals(cfg.mode)) {
            boolean sourceSync = separate && AudioSettings.SYNC_SOURCE.equals(cfg.perHitSync);
            java.util.List<double[]> candidates = new java.util.ArrayList<>();
            if (sourceSync) {
                for (double[] r : currentRanges(true, before, after)) candidates.add(new double[]{1, r[0], r[1] - r[0]});
            } else {
                candidates.add(piece);
            }
            String failure = null;
            for (double[] cand : candidates) {
                try {
                    plan = AudioSettings.planPiece(cfg, cand[0] > 0.5, cand[1], cand[2], soundDuration, hasOrig);
                    piece = cand;
                    break;
                } catch (AudioSettings.AudioException e) {
                    failure = e.getMessage();
                }
            }
            if (plan == null) {
                soundError.setText(failure == null ? "所选音频没有覆盖当前片段。" : failure);
                soundError.setVisibility(View.VISIBLE);
                updateSoundAuditionStatus();
                return;
            }
        }
        soundError.setVisibility(View.GONE);
        startDualAudition(cfg, plan, hasOrig, piece[1], piece[2], false);
        soundTrialPlaying = true;
        soundAuditionKey = soundKey();
        soundEverAuditioned = true;
        soundAuditionBtn.setText("■ 停止试听");
        updateSoundAuditionStatus();
    }

    /** Shared approximate audition: source clip (original gain) + imported audio (cut/gain). */
    private void startDualAudition(AudioSettings cfg, AudioSettings.Plan plan, boolean hasOrig,
                                   double sourceStartSec, double pieceDurationSec, boolean photo) {
        boolean original = AudioSettings.MODE_ORIGINAL.equals(cfg.mode);
        boolean custom = !original && plan != null;
        boolean useOrig = !custom || AudioSettings.MODE_MIX.equals(cfg.mode);
        if (!hasOrig) useOrig = false;
        float origGain = 1f;
        if (custom && useOrig) origGain = cfg.originalVolume / 100f;
        if (custom && !useOrig) origGain = 0f;
        try {
            long startMs = Math.round(sourceStartSec * 1000);
            player.seekTo(startMs);
            player.setVolume(useOrig ? origGain : 0f);
            player.play();
            if (custom && plan.active) {
                auditionPlayer.stop();
                auditionPlayer.clearMediaItems();
                auditionPlayer.setMediaItem(MediaItem.fromUri(Uri.fromFile(new File(cfg.file))));
                auditionPlayer.setVolume(cfg.audioVolume / 100f);
                auditionPlayer.seekTo(Math.max(0, Math.round(plan.audioStart * 1000)));
                auditionPlayer.prepare();
                auditionPlayer.play();
            }
            // if source-sync has a leading gap, imported audio should start later; approximation:
            auditionEndAtMs = System.currentTimeMillis() + Math.round(pieceDurationSec * 1000);
        } catch (Exception e) {
            Log.w(TAG, "audition failed", e);
        }
    }

    private void applySound() {
        if (soundDraft == null) return;
        AudioSettings cfg = soundDraft.normalized();
        if (!AudioSettings.MODE_ORIGINAL.equals(cfg.mode)) {
            if (soundPeaksPath == null || !new File(soundPeaksPath).isFile()) {
                soundError.setText("请先选择可用的音频文件，或切回「仅原声」。");
                soundError.setVisibility(View.VISIBLE);
                return;
            }
            double[] piece = soundAuditionPiece();
            try {
                AudioSettings.planPiece(cfg, piece[0] > 0.5, piece[1], piece[2], soundDuration, video != null && video.hasAudio());
            } catch (AudioSettings.AudioException e) {
                boolean anyCoverage = false;
                if (separate && AudioSettings.SYNC_SOURCE.equals(cfg.perHitSync)) {
                    for (double[] r : currentRanges(true, before, after)) {
                        try {
                            AudioSettings.planPiece(cfg, true, r[0], r[1] - r[0], soundDuration, video != null && video.hasAudio());
                            anyCoverage = true; break;
                        } catch (AudioSettings.AudioException ignored) {}
                    }
                }
                if (!anyCoverage) {
                    soundError.setText(e.getMessage());
                    soundError.setVisibility(View.VISIBLE);
                    return;
                }
            }
        }
        String key = soundKey();
        audio = cfg;
        if (!key.equals(soundAuditionKey)) soundStatus.setText("未试听当前设置，已直接应用");
        saveDraft();
        stopAllAuditions();
        soundDraft = null;
        setPage(PAGE_EXPORT);
        refreshExportUi();
    }

    private void closeSoundDiscard() {
        stopAllAuditions();
        soundDraft = null;
        setPage(PAGE_EXPORT);
        refreshExportUi();
    }

    // ================================================================== photo check page logic

    private void openPhotoPage() {
        if (job != null) return;
        stopAllAuditions();
        if (player.isPlaying()) player.pause();
        if (!FORMAT_MOTION.equals(exportFormat) && !FORMAT_LIVE.equals(exportFormat)) exportFormat = FORMAT_MOTION;
        if (photoBefore <= 0) photoBefore = before;
        if (photoAfter <= 0) photoAfter = after;
        if (!photoCoverTouched) photoCoverHit = focusKeptIndex();
        photoCoverHit = Math.max(0, Math.min(photoCoverHit, Math.max(0, keptCount() - 1)));
        setPage(PAGE_PHOTO);
        refreshPhotoUi();
    }

    private void refreshPhotoUi() {
        if (photoCheckTitle == null) return;
        boolean live = FORMAT_LIVE.equals(exportFormat);
        boolean sep = separate;
        photoFormatTitle.setText(live ? "Live Photo" : "Motion Photo");
        int count = sep ? keptCount() : 1;
        String unit = live ? "组" : "张";
        photoTarget.setText("目标：" + (live ? "iPhone 相册" : "Android 相册") + "　·　"
                + (sep ? "每球单独 " + count + " " + unit : "合成 1 " + unit)
                + (live ? "（同名 JPG + MOV）" : "（单张内嵌视频照片）"));
        List<Hit> kept = keptHits();
        photoCoverRow.setVisibility(View.VISIBLE);
        if (sep) {
            photoPrevCover.setVisibility(View.GONE);
            photoNextCover.setVisibility(View.GONE);
            photoCoverName.setText("各自进球帧");
            photoCoverHelp.setText("每球默认取各自进球帧；下方的微调会统一应用到全部照片。");
        } else {
            photoPrevCover.setVisibility(View.VISIBLE);
            photoNextCover.setVisibility(View.VISIBLE);
            photoCoverName.setText(kept.isEmpty() ? "—" : "第 " + String.format(Locale.US, "%02d", originalNumberForKept(photoCoverHit)) + " 球");
            photoCoverHelp.setText("左右切换已选进球，封面取该球进球帧，可再前后微调。");
        }
        photoOffsetLabel.setText(String.format(Locale.US, "%+.1f 秒", photoCoverOffset));
        photoOffMinus.setEnabled(photoCoverOffset > -10);
        photoOffPlus.setEnabled(photoCoverOffset < 10);
        photoOffReset.setEnabled(Math.abs(photoCoverOffset) > 1e-6);
        photoBeforeValue.setText(photoBefore + " 秒");
        photoAfterValue.setText(photoAfter + " 秒");
        photoBeforeMinus.setEnabled(photoBefore > DraftStore.BEFORE_MIN);
        photoBeforePlus.setEnabled(photoBefore < DraftStore.BEFORE_MAX);
        photoAfterMinus.setEnabled(photoAfter > DraftStore.AFTER_MIN);
        photoAfterPlus.setEnabled(photoAfter < DraftStore.AFTER_MAX);

        buildPhotoPieces();
        PhotoPolicy.Check check = PhotoPolicy.check(photoPolicyPieces());
        String unit2 = live ? "组" : "张";
        photoCheckButtons.removeAllViews();
        if (photoPieces.isEmpty()) {
            photoCheckTitle.setText("尚未选择进球");
            photoCheckTitle.setTextColor(Ui.AMBER);
            photoCheckText.setText("请返回复核勾选至少一球。");
            setCheckCardStyle(false);
            photoSaveBtn.setEnabled(false);
        } else if (check.ok) {
            photoCheckTitle.setText(PhotoPolicy.overTitle(check, sep));
            photoCheckTitle.setTextColor(LIME);
            photoCheckText.setText(PhotoPolicy.okText(photoPolicyPieces(), check, sep, unit2));
            setCheckCardStyle(true);
            photoSaveBtn.setEnabled(true);
        } else {
            photoCheckTitle.setText(PhotoPolicy.overTitle(check, sep));
            photoCheckTitle.setTextColor(Ui.AMBER);
            if (!sep) {
                photoCheckText.setText("可改为每球单独检查。要保留完整集锦和声音，请改用 MP4；不会自动丢球或去声。");
                Button single = button(this, "改为每球单独检查", Ui.STYLE_PRIMARY);
                single.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 44), 1.15f));
                single.setOnClickListener(v -> {
                    separate = true;
                    saveDraft();
                    refreshPhotoUi();
                });
                Button mp4 = button(this, "改用 MP4", Ui.STYLE_GHOST);
                LinearLayout.LayoutParams m4p = new LinearLayout.LayoutParams(0, dp(this, 44), 1f);
                m4p.leftMargin = dp(this, 8);
                mp4.setLayoutParams(m4p);
                mp4.setOnClickListener(v -> switchPhotoToMp4());
                photoCheckButtons.addView(single);
                photoCheckButtons.addView(mp4);
            } else {
                photoCheckText.setText("可缩短上面的「照片专用范围」，或改用 MP4；不会自动丢球或去声。");
                Button mp4 = button(this, "改用 MP4", Ui.STYLE_GHOST);
                mp4.setLayoutParams(new LinearLayout.LayoutParams(0, dp(this, 44), 1f));
                mp4.setOnClickListener(v -> switchPhotoToMp4());
                photoCheckButtons.addView(mp4);
                photoCheckButtons.addView(space(this));
            }
            setCheckCardStyle(false);
            photoSaveBtn.setEnabled(false);
        }
        photoBottomHint.setText(live
                ? "输出：手机存储 / DCIM / 篮刻 · 同名 JPG + MOV 成对生成；导入 iPhone 相册时须一起选择"
                : "输出：手机存储 / Pictures / 篮刻 · 每张 *MP.jpg 内嵌视频与声音，请保留原件");
        photoSaveBtn.setText(live ? "保存配对资源到相册" : "保存到相册");
        photoSaveBtn.setContentDescription(photoSaveBtn.isEnabled() ? "保存动态照片到相册" : "请先解决时长超限再保存");
        photoAuditionBtn.setText(photoAuditionPlaying ? "■ 停止试听" : "▶ 试听动态");
        photoAuditionBtn.setEnabled(!photoPieces.isEmpty());
        // cover preview
        if (!photoPieces.isEmpty() && !photoCovers.isEmpty()) {
            double srcT = photoCoverSourceTime(photoPieces, photoCovers, 0);
            String badge = sep ? "封面候选 · 第 01 球（共 " + photoPieces.size() + " " + unit + "）"
                    : "封面候选 · 第 " + String.format(Locale.US, "%02d", originalNumberForKept(photoCoverHit)) + " 球";
            photoCoverBadge.setText(badge);
            photoCoverImage.setImageDrawable(null);
            loadThumbAsync(videoFile.getAbsolutePath(), srcT, photoCoverImage, null, dp(this, 720), dp(this, 380));
        }
    }

    private void setCheckCardStyle(boolean ok) {
        photoCheckCard.setBackground(round(ok ? 0xFF1B271E : 0xFF231C15, dp(this, 12), dp(this, 1), ok ? 0xFF40552D : 0xFF6A4F2C));
    }

    private List<Hit> keptHits() {
        List<Hit> out = new ArrayList<>();
        for (Hit h : events) if (h.keep) out.add(h);
        return out;
    }

    private int originalNumberForKept(int keptIndex) {
        int k = 0;
        for (int i = 0; i < events.size(); i++) {
            if (!events.get(i).keep) continue;
            if (k == keptIndex) return i + 1;
            k++;
        }
        return Math.min(events.size(), keptIndex + 1);
    }

    private List<double[]> photoClipsFor(int index, boolean sep) {
        List<double[]> out = new ArrayList<>();
        double dur = durationMs() / 1000.0;
        if (sep) {
            for (Hit h : keptHits()) {
                double s = Math.max(0, h.time - photoBefore), e = Math.min(dur, h.time + photoAfter);
                if (e > s) out.add(new double[]{s, e});
            }
            return out;
        }
        // merged: build via intervals on events with photo range
        List<double[]> merged = intervals(events, photoBefore, photoAfter, dur, true);
        return merged;
    }

    private void buildPhotoPieces() {
        photoPieces.clear();
        photoCovers.clear();
        List<Hit> kept = keptHits();
        if (kept.isEmpty()) return;
        double dur = durationMs() / 1000.0;
        if (separate) {
            int k = 0;
            for (Hit h : kept) {
                double s = Math.max(0, h.time - photoBefore), e = Math.min(dur, h.time + photoAfter);
                if (e <= s) { k++; continue; }
                photoPieces.add(new double[]{s, e});
                double local = (h.time - s) + photoCoverOffset;
                photoCovers.add(new double[]{PhotoPolicy.clampCover(local, e - s)});
                k++;
            }
        } else {
            List<double[]> merged = intervals(events, photoBefore, photoAfter, dur, true);
            if (merged.isEmpty()) return;
            photoPieces.addAll(merged);
            int idx = Math.max(0, Math.min(photoCoverHit, kept.size() - 1));
            double hitTime = kept.get(idx).time;
            double cover = -1;
            double cursor = 0;
            for (double[] clip : merged) {
                double len = clip[1] - clip[0];
                if (hitTime >= clip[0] - 1e-6 && hitTime <= clip[1] + 1e-6) {
                    cover = cursor + PhotoPolicy.clampCover((hitTime - clip[0]) + photoCoverOffset, len);
                    break;
                }
                cursor += len;
            }
            if (cover < 0) cover = merged.get(0)[0] < 0 ? 0 : 0;
            photoCovers.add(new double[]{cover});
        }
    }

    private List<PhotoPolicy.Piece> photoPolicyPieces() {
        List<PhotoPolicy.Piece> out = new ArrayList<>();
        if (separate) {
            for (int i = 0; i < events.size(); i++) {
                Hit h = events.get(i);
                if (!h.keep) continue;
                double s = Math.max(0, h.time - photoBefore), e = Math.min(durationMs() / 1000.0, h.time + photoAfter);
                if (e > s) out.add(new PhotoPolicy.Piece("第 " + (i + 1) + " 球", e - s));
            }
        } else if (!photoPieces.isEmpty()) {
            double total = 0;
            for (double[] r : photoPieces) total += r[1] - r[0];
            out.add(new PhotoPolicy.Piece("集锦", total));
        }
        return out;
    }

    private double photoCoverSourceTime(List<double[]> pieces, List<double[]> covers, int index) {
        double local = covers.get(Math.min(index, covers.size() - 1))[0];
        java.util.ArrayList<double[]> clips = new java.util.ArrayList<>();
        if (separate) clips.add(pieces.get(index));
        else clips.addAll(pieces);
        for (double[] clip : clips) {
            double len = clip[1] - clip[0];
            if (local <= len + 1e-9) return clip[0] + Math.max(0, Math.min(len - 0.01, local));
            local -= len;
        }
        double[] lastClip = clips.get(clips.size() - 1);
        return lastClip[1] - 0.05;
    }

    private void cyclePhotoCover(int delta) {
        int n = keptCount();
        if (n <= 0) return;
        photoCoverHit = ((photoCoverHit + delta) % n + n) % n;
        photoCoverTouched = true;
        stopAllAuditions();
        saveDraft();
        refreshPhotoUi();
    }

    private void nudgePhotoOffset(double delta) {
        setPhotoOffset(photoCoverOffset + delta);
    }

    private void setPhotoOffset(double value) {
        photoCoverOffset = Math.max(-10.0, Math.min(10.0, Math.round(value * 10.0) / 10.0));
        stopAllAuditions();
        saveDraft();
        refreshPhotoUi();
    }

    private void changePhotoRange(int delta, boolean beforeSide) {
        if (beforeSide) photoBefore = Math.max(DraftStore.BEFORE_MIN, Math.min(DraftStore.BEFORE_MAX, photoBefore + delta));
        else photoAfter = Math.max(DraftStore.AFTER_MIN, Math.min(DraftStore.AFTER_MAX, photoAfter + delta));
        stopAllAuditions();
        saveDraft();
        refreshPhotoUi();
    }

    private void togglePhotoAudition() {
        if (photoAuditionPlaying) { stopAllAuditions(); return; }
        if (photoPieces.isEmpty()) return;
        AudioSettings cfg = audio.normalized();
        boolean hasOrig = video != null && video.hasAudio();
        boolean perHit = separate;
        double sourceStart = photoPieces.get(0)[0];
        double duration = 0;
        if (separate) {
            double[] r = photoPieces.get(0);
            duration = r[1] - r[0];
        } else {
            for (double[] r : photoPieces) duration += r[1] - r[0];
        }
        AudioSettings.Plan plan = null;
        if (!AudioSettings.MODE_ORIGINAL.equals(cfg.mode)) {
            try {
                plan = AudioSettings.planPiece(cfg, perHit, sourceStart, duration, refreshAudioDuration(cfg), hasOrig);
            } catch (AudioSettings.AudioException e) {
                photoAuditionStatus.setText(e.getMessage());
                photoAuditionStatus.setTextColor(Ui.AMBER);
                return;
            }
        }
        startDualAudition(cfg, plan, hasOrig, sourceStart, duration, true);
        photoAuditionPlaying = true;
        photoAuditionBtn.setText("■ 停止试听");
        photoAuditionStatus.setText("正在试听（静帧封面 + 当前范围与声音；不写入文件）");
        photoAuditionStatus.setTextColor(LIME);
    }

    private double refreshAudioDuration(AudioSettings cfg) {
        if (cfg.file != null && cfg.duration <= 0) {
            double d = AudioStore.durationSeconds(cfg.file);
            if (d > 0) cfg.duration = d;
        }
        return cfg.duration;
    }

    private void switchPhotoToMp4() {
        stopAllAuditions();
        exportFormat = FORMAT_MP4;
        saveDraft();
        setPage(PAGE_EXPORT);
        refreshExportUi();
    }

    private void closePhotoBack() {
        stopAllAuditions();
        setPage(PAGE_EXPORT);
        refreshExportUi();
    }

    private void savePhotoExport() {
        if (job != null) return;
        if (photoPieces.isEmpty()) return;
        boolean live = FORMAT_LIVE.equals(exportFormat);
        stopAllAuditions();
        int count = separate ? photoPieces.size() : 1;
        long[] covers = new long[count];
        for (int i = 0; i < count && i < photoCovers.size(); i++) covers[i] = Math.round(photoCovers.get(i)[0] * 1000.0);
        ExportRequest req = new ExportRequest();
        req.format = exportFormat;
        req.separate = separate;
        req.audio = audio.normalized();
        req.ranges = new ArrayList<>();
        for (double[] r : photoPieces) req.ranges.add(new double[]{r[0], r[1]});
        req.coversMs = covers;
        req.stem = displayName.contains(".") ? displayName.substring(0, displayName.lastIndexOf('.')) : displayName;
        saveDraft();
        startExportRequest(req);
    }

    // ================================================================== dialogs / static helpers

    private void showErrorDialog(String title, String message) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton("知道了", null).show();
    }

    private void showHelp() {
        String text = "1. 选择视频：找出可能的进球，再由你挑选；视频只在手机上处理。再次选择同一视频可继续复核。\n"
                + "2. 准备识别：机位可选自动 / 固定 / 跟拍（实验中）；片段时长默认进球前 6 秒、进球后 3 秒，识别后也能改，不用重扫。\n"
                + "3. 识别中先寻找投篮再核对投篮，两步共用一条总进度；可取消，取消或返回都会先确认。中断后草稿还在。\n"
                + "4. 进球复核：点候选快速回看前 2 秒到后 2 秒；点左侧方框只切换保留 / 排除，可撤销。"
                + "「＋ 补记」在当前播放位置补记，0.5 秒内恢复原点。「看完整片段」按当前保留秒数预览。\n"
                + "5. 导出设置：MP4 视频 / WebP 动图（无声）/ Motion Photo（Android · 开发中）/ Live Photo（iOS · 开发中），"
                + "可选合成集锦或每球单独。\n"
                + "6. 声音：MP4 / Motion Photo / Live Photo 可选用本地音频（不请求麦克风）。仅原声为默认；与原声混合或替换原声，"
                + "可试听、调音量、循环（仅配乐）、结尾淡出；合成只铺一次，每球单独可选按原片时间同步。"
                + "短音频不自动循环，余段混合保留原声 / 替换静音；输出限幅。WebP 始终无声但暂存设置。\n"
                + "7. 动态照片：当前在研版配置单个不超过 30 秒（非平台通用上限），超限可改为每球单独、缩短照片专用范围或改用 MP4。"
                + "Motion Photo 写入 Pictures/篮刻（*MP.jpg 单张内嵌视频）；Live Photo 写入 DCIM/篮刻（同名 JPG + MOV 需一起导入 iPhone）。"
                + "开发预览中只称资源已生成，相册识别与朋友圈动态需按机型验证。\n"
                + "8. 草稿自动保存；未保存时会显示「草稿未保存 · 重试」。";
        new AlertDialog.Builder(this).setTitle("使用说明").setMessage(text)
                .setPositiveButton("知道了", null).show();
    }

    // ---- static helpers mirrored from the desktop app (used by tests & exports)

    static List<double[]> intervals(List<Hit> source, int before, int after, double duration, boolean merge) {
        List<Hit> sorted = new ArrayList<>(source);
        sorted.sort((a, b) -> Double.compare(a.time, b.time));
        List<double[]> result = new ArrayList<>();
        for (Hit hit : sorted) {
            if (!hit.keep) continue;
            double a = Math.max(0, hit.time - before);
            double b = Math.min(duration, hit.time + after);
            if (b <= a) continue;
            if (merge && !result.isEmpty() && result.get(result.size() - 1)[1] >= a - 1e-9) {
                double[] last = result.get(result.size() - 1);
                last[1] = Math.max(last[1], b);
            } else {
                result.add(new double[]{a, b});
            }
        }
        return result;
    }

    static String stampMs(long ms) {
        long s = Math.max(0, ms) / 1000;
        return stamp(s);
    }

    static String stampSeconds(double seconds) {
        return stamp((long) Math.max(0, seconds));
    }

    static String stamp(long totalSeconds) {
        long h = totalSeconds / 3600, m = (totalSeconds % 3600) / 60, s = totalSeconds % 60;
        return h > 0 ? String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
                : String.format(Locale.US, "%02d:%02d", m, s);
    }
}
