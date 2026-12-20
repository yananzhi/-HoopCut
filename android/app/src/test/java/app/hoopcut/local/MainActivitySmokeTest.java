package app.hoopcut.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.AlertDialog;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowToast;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** JVM (Robolectric) UI 1.0 smoke tests for the Android screens and pure editing rules. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, qualifiers = "w360dp-h754dp-port")
public class MainActivitySmokeTest {

    private static void collect(View view, List<View> out) {
        out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), out);
        }
    }

    private static List<View> all(View root) {
        List<View> out = new ArrayList<>();
        collect(root, out);
        return out;
    }

    private static boolean isShown(View view) {
        while (view != null) {
            if (view.getVisibility() != View.VISIBLE) return false;
            android.view.ViewParent p = view.getParent();
            view = p instanceof View ? (View) p : null;
        }
        return true;
    }

    private static TextView byText(View root, String text) {
        for (View v : all(root)) {
            if (v instanceof TextView && text.contentEquals(((TextView) v).getText()) && isShown(v)) return (TextView) v;
        }
        return null;
    }

    private static Button buttonByText(View root, String text) {
        for (View v : all(root)) {
            if (v instanceof Button && text.contentEquals(((Button) v).getText()) && isShown(v)) return (Button) v;
        }
        return null;
    }

    private static TextView textContaining(View root, String needle) {
        for (View v : all(root)) {
            if (v instanceof TextView && ((TextView) v).getText().toString().contains(needle) && isShown(v)) return (TextView) v;
        }
        return null;
    }

    private static void assertText(View root, String text) {
        assertNotNull("expected text: " + text, byText(root, text));
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(target, args);
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    private static File fakeVideo(MainActivity activity, String name, int bytes) throws Exception {
        File video = new File(activity.getFilesDir(), "videos/" + name);
        assertTrue(video.getParentFile().isDirectory() || video.getParentFile().mkdirs());
        try (FileOutputStream out = new FileOutputStream(video)) {
            for (int i = 0; i < bytes; i++) out.write(i % 251);
        }
        return video;
    }

    private static void loadVideo(MainActivity activity, File video, String name, long durationMs) throws Exception {
        VideoScan.Video meta = new VideoScan.Video(durationMs, 1080, 1920, 0, "H264", true);
        invoke(activity, "applyLoadedVideo", new Class[]{File.class, String.class, VideoScan.Video.class, long.class},
                video, name, meta, video.length());
    }

    private static int page(MainActivity activity) throws Exception {
        return (Integer) field(activity, "currentPage");
    }

    @Test public void startScreenShowsIntro() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        View root = activity.findViewById(android.R.id.content);
        assertText(root, "篮刻");
        assertText(root, "帮助");
        assertText(root, "从一段篮球录像开始");
        assertText(root, "找出可能的进球，再由你挑选。\n视频只在手机上处理。");
        assertText(root, "＋ 选择视频");
        assertText(root, "再次选择同一视频可继续复核");
        // The prepare / review screens are not visible on the intro page.
        assertNull(byText(root, "开始识别"));
        assertNull(byText(root, "进球复核"));
        controller.pause().stop().destroy();
    }

    @Test public void prepareAndDraftPriorityFlow() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        View root = activity.findViewById(android.R.id.content);
        File video = fakeVideo(activity, "prepare.mp4", 64);
        loadVideo(activity, video, "周六投篮练习.mp4", 30000);
        assertEquals(1, page(activity));
        assertText(root, "准备识别");
        assertText(root, "周六投篮练习.mp4");
        assertText(root, "1080p · 有原声 · 已复制到本机");
        assertText(root, "拍摄机位");
        assertText(root, "不确定时用自动。跟拍识别仍在实验中。");
        assertText(root, "前 6 秒 / 后 3 秒 ›");
        assertText(root, "识别后也可以改，不用重扫。");
        assertTrue(buttonByText(root, "开始识别").isEnabled());
        Button auto = buttonByText(root, "自动");
        Button fixed = buttonByText(root, "固定");
        Button moving = buttonByText(root, "跟拍");
        assertTrue(auto.getContentDescription().toString().endsWith("已选中"));
        assertFalse(fixed.getContentDescription().toString().endsWith("已选中"));
        fixed.performClick();
        assertTrue(fixed.getContentDescription().toString().endsWith("已选中"));
        assertTrue(auto.getContentDescription().toString().endsWith("，已选中") || !auto.getContentDescription().toString().endsWith("已选中"));
        DraftStore.Saved saved = DraftStore.load(DraftStore.fileFor(activity, video));
        assertNotNull("prepare changes autosave draft", saved);
        assertEquals(1, saved.mode);

        // Detecting hits saves a draft; reloading the same file prioritises continue-review.
        invoke(activity, "detected", new Class[]{List.class}, Arrays.asList(
                new Shots.Event(7.0, 0.8), new Shots.Event(17.0, 0.7), new Shots.Event(27.0, 0.9)));
        assertEquals(3, page(activity));
        assertEquals(3, ((List<?>) field(activity, "events")).size());
        loadVideo(activity, video, "周六投篮练习.mp4", 30000);
        assertEquals(1, page(activity));
        assertText(root, "发现上次复核草稿");
        assertTrue(textContaining(root, "已选 3 / 3 个进球 · 已识别完成") != null);
        Button cont = buttonByText(root, "继续复核（已选 3 球）");
        assertNotNull(cont);
        assertNotNull(buttonByText(root, "重新识别"));
        assertNull("start button is replaced by draft actions", buttonByText(root, "开始识别"));
        cont.performClick();
        assertEquals(3, page(activity));
        assertNotNull(buttonByText(root, "导出设置 · 已选 3 / 3"));
        controller.pause().stop().destroy();
    }

    @Test public void reviewSelectionUndoFilterAndPreview() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        View root = activity.findViewById(android.R.id.content);
        File video = fakeVideo(activity, "review.mp4", 96);
        loadVideo(activity, video, "demo.mp4", 30000);
        setField(activity, "before", 6);
        setField(activity, "after", 3);
        invoke(activity, "detected", new Class[]{List.class}, Arrays.asList(
                new Shots.Event(7.0, 0.8), new Shots.Event(15.0, 0.7), new Shots.Event(21.0, 0.7, "coarse"),
                new Shots.Event(26.0, 0.9)));
        assertEquals(3, page(activity));
        assertText(root, "进球复核");
        assertText(root, "全部 4");
        assertText(root, "需核对 1");
        assertText(root, "导出设置 · 已选 4 / 4");
        assertTrue(textContaining(root, "00:07") != null);

        @SuppressWarnings("unchecked")
        Map<Integer, Object> rows = (Map<Integer, Object>) field(activity, "reviewRowsByIndex");
        assertEquals(4, rows.size());
        Object pendingRow = rows.get(2);
        TextView kind = (TextView) field(pendingRow, "kind");
        assertEquals("◇ 需核对", kind.getText().toString());
        View pendingView = (View) field(pendingRow, "row");
        assertTrue(pendingView.getContentDescription().toString().contains("需核对"));
        Object firstRow = rows.get(0);
        TextView firstKind = (TextView) field(firstRow, "kind");
        assertEquals("自动", firstKind.getText().toString());
        assertEquals("第 1 球，7 秒，自动候选，回看", ((View) field(firstRow, "row")).getContentDescription().toString());

        // Uncheck the second row -> count changes, undo bar appears; undo restores.
        HitCheckBox second = (HitCheckBox) field(rows.get(1), "check");
        assertTrue(second.isChecked());
        second.setChecked(false);
        assertNotNull(buttonByText(root, "撤销"));
        assertText(root, "第 2 球已排除");
        assertText(root, "导出设置 · 已选 3 / 4");
        DraftStore.Saved saved = DraftStore.load(DraftStore.fileFor(activity, video));
        assertNotNull(saved);
        assertFalse(saved.events.get(1).keep);
        buttonByText(root, "撤销").performClick();
        assertNull(byText(root, "第 2 球已排除"));
        assertText(root, "导出设置 · 已选 4 / 4");
        // Uncheck again and keep it excluded for the draft assertion below.
        ((HitCheckBox) field(rows.get(1), "check")).setChecked(false);
        assertText(root, "导出设置 · 已选 3 / 4");

        // Filter: only the pending row remains.
        buttonByText(root, "需核对 1").performClick();
        rows = (Map<Integer, Object>) field(activity, "reviewRowsByIndex");
        assertEquals(1, rows.size());
        assertTrue(rows.containsKey(2));
        assertNotNull(buttonByText(root, "排除此项"));
        buttonByText(root, "全部 4").performClick();
        rows = (Map<Integer, Object>) field(activity, "reviewRowsByIndex");
        assertEquals(4, rows.size());

        // Preview quick look = hit-2s .. hit+2s (7000 -> [5000, 9000]).
        invoke(activity, "previewHit", new Class[]{int.class, String.class}, 0, "quick");
        assertEquals(0, ((Integer) field(activity, "selectedHit")).intValue());
        assertEquals("quick", field(activity, "previewMode"));
        assertEquals(9000L, ((Long) field(activity, "limitMs")).longValue());
        assertTrue(((TextView) field(activity, "reviewBadge")).getText().toString().startsWith("快速回看 · 第 01 球"));
        // Full export clip for hit 1: [1s, 10s] -> limit 10000.
        invoke(activity, "previewHit", new Class[]{int.class, String.class}, 0, "full");
        assertEquals(10000L, ((Long) field(activity, "limitMs")).longValue());
        assertTrue(((TextView) field(activity, "reviewBadge")).getText().toString().contains("完整片段"));
        assertTrue(buttonByText(root, "↺ 快速回看") != null);

        // Manual mark at 12.5s + within-0.5s restore.
        invoke(activity, "seekTo", new Class[]{long.class, boolean.class}, 12500L, true);
        invoke(activity, "markHitByUser", new Class[]{});
        List<Hit> events = (List<Hit>) field(activity, "events");
        assertEquals(5, events.size());
        assertEquals(events.toString(), 12.5, events.get(1).time, 1e-9);
        assertTrue(events.get(1).manual);
        assertEquals(1, ((Integer) field(activity, "selectedHit")).intValue());
        assertText(root, "导出设置 · 已选 4 / 5");
        invoke(activity, "seekTo", new Class[]{long.class, boolean.class}, 12700L, true);
        invoke(activity, "markHitByUser", new Class[]{});
        events = (List<Hit>) field(activity, "events");
        assertEquals("within 0.5 s restores the original point instead of duplicating", 5, events.size());
        assertEquals(12.5, events.get(1).time, 1e-9);
        assertTrue(events.get(1).keep);
        assertTrue(String.valueOf(ShadowToast.getTextOfLatestToast()).contains("已保留该球"));

        saved = DraftStore.load(DraftStore.fileFor(activity, video));
        assertNotNull(saved);
        assertEquals(5, saved.events.size());
        assertEquals("coarse", saved.events.get(3).source);
        assertEquals(12.5, saved.events.get(1).time, 1e-9);
        controller.pause().stop().destroy();
    }

    @Test public void detailEditApplyAndDiscard() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        View root = activity.findViewById(android.R.id.content);
        File video = fakeVideo(activity, "detail.mp4", 128);
        loadVideo(activity, video, "detail.mp4", 30000);
        invoke(activity, "detected", new Class[]{List.class}, Arrays.asList(
                new Shots.Event(10.0, 0.8), new Shots.Event(20.0, 0.8)));
        assertEquals(3, page(activity));
        invoke(activity, "openDetail", new Class[]{int.class}, 0);
        assertEquals(4, page(activity));
        assertText(root, "片段时长");
        assertTrue(buttonByText(root, "应用到所有片段").isEnabled());
        assertTrue(textContaining(root, "00:04") != null);
        // temp change: before 6 -> 7, after 3 -> 2
        buttonByText(root, "＋").performClick(); // first plus belongs to before
        assertEquals(7, ((Integer) field(activity, "detailBefore")).intValue());
        assertEquals(6, ((Integer) field(activity, "before")).intValue());
        // Back discards temporary changes.
        activity.onBackPressed();
        assertEquals(3, page(activity));
        assertEquals(6, ((Integer) field(activity, "before")).intValue());

        invoke(activity, "openDetail", new Class[]{int.class}, 0);
        buttonByText(root, "＋").performClick();
        buttonByText(root, "应用到所有片段").performClick();
        assertEquals(3, page(activity));
        assertEquals(7, ((Integer) field(activity, "before")).intValue());
        assertTrue(((Boolean) field(activity, "scanned")).booleanValue());
        DraftStore.Saved saved = DraftStore.load(DraftStore.fileFor(activity, video));
        assertNotNull(saved);
        assertEquals(7, saved.before);
        assertTrue(saved.scanned);
        controller.pause().stop().destroy();
    }

    @Test public void exportPageFormatsModesAndWebpSilent() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        View root = activity.findViewById(android.R.id.content);
        File video = fakeVideo(activity, "export.mp4", 160);
        loadVideo(activity, video, "周六投篮练习.mp4", 30000);
        invoke(activity, "detected", new Class[]{List.class}, Arrays.asList(
                new Shots.Event(7.0, 0.8), new Shots.Event(17.0, 0.8), new Shots.Event(27.0, 0.9)));
        invoke(activity, "openExportPage", new Class[]{});
        assertEquals(5, page(activity));
        assertText(root, "导出设置");
        assertText(root, "MP4 视频");
        assertText(root, "保留原声或配音");
        assertText(root, "WebP 动图");
        assertText(root, "Motion Photo");
        assertText(root, "Live Photo");
        assertText(root, "合成集锦");
        assertText(root, "每球单独");
        assertEquals("mp4", field(activity, "exportFormat"));
        assertText(root, "1 个 MP4 视频 · 00:27");
        assertTrue(buttonByText(root, "保存到相册 · 1 个") != null);
        assertTrue(textContaining(root, "保留原声") != null);

        Object webp = ((Object[]) field(activity, "exportCards"))[1];
        ((View) field(webp, "root")).performClick();
        assertEquals("webp", field(activity, "exportFormat"));
        assertText(root, "WebP 动图始终无声");
        assertText(root, "不支持音频 · 切回有声格式恢复");
        assertText(root, "1 份 WebP 动图 · 00:27");
        Button separateBtn = buttonByText(root, "每球单独");
        separateBtn.performClick();
        assertTrue((Boolean) field(activity, "separate"));
        assertText(root, "3 份 WebP 动图 · 每球 9 秒");
        assertTrue(buttonByText(root, "保存到相册 · 3 个") != null);

        // Back to MP4 restores the stored sound summary.
        ((View) field(((Object[]) field(activity, "exportCards"))[0], "root")).performClick();
        assertEquals("mp4", field(activity, "exportFormat"));
        assertText(root, "3 个 MP4 视频 · 每球 9 秒");
        assertTrue(textContaining(root, "保留原声") != null);

        // Motion Photo -> photo compatibility check page; CTA label changes.
        ((View) field(((Object[]) field(activity, "exportCards"))[2], "root")).performClick();
        assertEquals("motion", field(activity, "exportFormat"));
        assertTrue(buttonByText(root, "检查照片兼容性") != null);
        assertTrue(textContaining(root, "检查单球时长、封面与目标相册。") != null);
        controller.pause().stop().destroy();
    }

    @Test public void photoCheckLimitAndAlternatives() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        View root = activity.findViewById(android.R.id.content);
        File video = fakeVideo(activity, "photo.mp4", 192);
        loadVideo(activity, video, "photo.mp4", 100000);
        setField(activity, "before", 10);
        setField(activity, "after", 10);
        invoke(activity, "detected", new Class[]{List.class}, Arrays.asList(
                new Shots.Event(10.0, 0.8), new Shots.Event(40.0, 0.8), new Shots.Event(70.0, 0.8)));
        setField(activity, "exportFormat", "motion");
        setField(activity, "selectedHit", 1);
        invoke(activity, "openPhotoPage", new Class[]{});
        assertEquals(7, page(activity));
        assertText(root, "检查动态照片");
        assertText(root, "Motion Photo");
        assertText(root, "开发预览");
        assertTrue(textContaining(root, "目标：Android 相册") != null);
        assertTrue(textContaining(root, "合成 1 张") != null);
        // default cover candidate follows the focused retained hit (2nd kept = 第 02 球)
        TextView coverName = (TextView) field(activity, "photoCoverName");
        assertEquals("第 02 球", coverName.getText().toString());
        TextView title = (TextView) field(activity, "photoCheckTitle");
        assertTrue(title.getText().toString(), title.getText().toString().contains("超出当前配置（30 秒）"));
        TextView text = (TextView) field(activity, "photoCheckText");
        assertTrue(text.getText().toString().contains("改为每球单独"));
        Button save = (Button) field(activity, "photoSaveBtn");
        assertFalse(save.isEnabled());
        // switch to per-hit -> each clip is 20 s <= 30 s and save is enabled
        ViewGroup buttons = (ViewGroup) field(activity, "photoCheckButtons");
        Button single = null;
        for (int i = 0; i < buttons.getChildCount(); i++) {
            View v = buttons.getChildAt(i);
            if (v instanceof Button && "改为每球单独检查".equals(((Button) v).getText().toString())) single = (Button) v;
        }
        assertNotNull(single);
        single.performClick();
        assertTrue((Boolean) field(activity, "separate"));
        assertTrue(title.getText().toString().contains("检查通过"));
        assertTrue(save.isEnabled());
        // cover offset & photo-only range steppers
        double before = (Double) field(activity, "photoCoverOffset");
        buttonByText(root, "＋0.5 秒").performClick();
        assertEquals(before + 0.5, (Double) field(activity, "photoCoverOffset"), 1e-9);
        assertEquals(10, ((Integer) field(activity, "photoBefore")).intValue());
        DraftStore.Saved saved = DraftStore.load(DraftStore.fileFor(activity, video));
        assertNotNull(saved);
        assertTrue(saved.separate);
        assertEquals("motion", saved.exportFormat);
        assertEquals(10, saved.photoBefore);
        controller.pause().stop().destroy();
    }

    @Test public void soundPageDefaultsApplyAndDiscard() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        View root = activity.findViewById(android.R.id.content);
        File video = fakeVideo(activity, "sound.mp4", 224);
        loadVideo(activity, video, "sound.mp4", 30000);
        invoke(activity, "detected", new Class[]{List.class}, Arrays.asList(new Shots.Event(7.0, 0.8)));
        invoke(activity, "openExportPage", new Class[]{});
        invoke(activity, "openSoundPage", new Class[]{});
        assertEquals(6, page(activity));
        assertText(root, "声音");
        assertTrue(textContaining(root, "合成集锦示例") != null);
        assertText(root, "尚未选择音频");
        assertTrue(textContaining(root, "不请求麦克风") != null);
        Button apply = (Button) field(activity, "soundApplyBtn");
        assertTrue(apply.isEnabled());

        // Simulate a chosen audio file (export copies it into private storage in the real picker flow).
        AudioSettings draft = (AudioSettings) field(activity, "soundDraft");
        File dummyAudio = new File(activity.getFilesDir(), "audio/demo.m4a");
        assertTrue(dummyAudio.getParentFile().isDirectory() || dummyAudio.getParentFile().mkdirs());
        try (FileOutputStream out = new FileOutputStream(dummyAudio)) { out.write(new byte[]{1, 2, 3, 4}); }
        draft.file = dummyAudio.getAbsolutePath();
        draft.duration = 4.0;
        draft.start = 0.0;
        draft.mode = AudioSettings.MODE_MIX;
        draft.originalVolume = 35;
        draft.audioVolume = 80;
        setField(activity, "soundDuration", 4.0);
        setField(activity, "soundPeaksPath", draft.file);
        setField(activity, "soundPeaks", new float[]{0.2f, 0.5f, 0.9f});
        invoke(activity, "refreshSoundUi", new Class[]{});
        TextView fileName = (TextView) field(activity, "soundFileName");
        assertEquals("demo.m4a", fileName.getText().toString());
        assertTrue(((TextView) field(activity, "soundUsageLabel")).getText().toString().contains("使用"));
        assertTrue(((TextView) field(activity, "soundNotes")).getText().toString().contains("不自动循环"));
        assertTrue(apply.isEnabled());

        apply.performClick();
        assertEquals(5, page(activity));
        AudioSettings applied = (AudioSettings) field(activity, "audio");
        assertEquals(AudioSettings.MODE_MIX, applied.mode);
        assertTrue(textContaining(root, "与原声混合 · demo.m4a") != null);
        DraftStore.Saved saved = DraftStore.load(DraftStore.fileFor(activity, video));
        assertNotNull(saved);
        assertEquals(AudioSettings.MODE_MIX, saved.audio.mode);
        assertEquals("demo.m4a", new File(saved.audio.file).getName());

        // Re-open, switch to only-original, apply; custom settings are replaced.
        invoke(activity, "openSoundPage", new Class[]{});
        invoke(activity, "changeSoundMode", new Class[]{String.class}, AudioSettings.MODE_ORIGINAL);
        ((Button) field(activity, "soundApplyBtn")).performClick();
        assertEquals(5, page(activity));
        assertEquals(AudioSettings.MODE_ORIGINAL, ((AudioSettings) field(activity, "audio")).mode);
        assertTrue(textContaining(root, "保留原声") != null);

        // Missing file is flagged amber on the export page instead of being silently ignored.
        AudioSettings missing = ((AudioSettings) field(activity, "audio")).copy();
        missing.mode = AudioSettings.MODE_REPLACE;
        missing.file = new File(activity.getFilesDir(), "audio/gone.mp3").getAbsolutePath();
        setField(activity, "audio", missing);
        invoke(activity, "refreshExportUi", new Class[]{});
        assertTrue(textContaining(root, "音频文件缺失 · 请重新选择") != null);
        controller.pause().stop().destroy();
    }

    @Test public void helpDialogExplainsNewFeatures() {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        activity.findViewById(android.R.id.content);
        Button help = null;
        for (View v : all(activity.findViewById(android.R.id.content))) {
            if (v instanceof Button && "帮助".equals(((Button) v).getText().toString()) && isShown(v)) { help = (Button) v; break; }
        }
        assertNotNull(help);
        assertTrue(help.performClick());
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        assertEquals("使用说明", String.valueOf(Shadows.shadowOf(dialog).getTitle()));
        String message = String.valueOf(Shadows.shadowOf(dialog).getMessage());
        assertTrue(message.contains("Motion Photo"));
        assertTrue(message.contains("Live Photo"));
        assertTrue(message.contains("自定义音频") || message.contains("本地音频"));
        assertTrue(message.contains("30 秒"));
        assertTrue(message.contains("补记"));
        dialog.dismiss();
        controller.pause().stop().destroy();
    }

    @Test public void draftRoundTripWithAudioAndSource() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        File video = new File(context.getFilesDir(), "videos/sample.mp4");
        assertTrue(video.getParentFile().isDirectory() || video.getParentFile().mkdirs());
        try (FileOutputStream out = new FileOutputStream(video)) {
            out.write(new byte[]{1, 2, 3, 4});
        }
        File draft = DraftStore.fileFor(context, video);
        assertEquals(draft, DraftStore.fileFor(context, video));
        List<Hit> events = new ArrayList<>();
        events.add(new Hit(8.097, true, false));
        events.add(new Hit(16.478, false, true, "manual"));
        events.add(new Hit(20.9, true, false, "coarse"));
        DraftStore.save(draft, events, 8, 4, true, 1);
        DraftStore.Saved legacy = DraftStore.load(draft);
        assertNotNull(legacy);
        assertEquals(3, legacy.events.size());
        assertEquals("refined", legacy.events.get(0).source);
        assertEquals("manual", legacy.events.get(1).source);
        assertEquals("coarse", legacy.events.get(2).source);
        assertEquals(AudioSettings.MODE_ORIGINAL, legacy.audio.mode);
        assertEquals("mp4", legacy.exportFormat);
        assertFalse(legacy.separate);
        assertEquals(8, legacy.before);
        assertEquals(4, legacy.after);
        assertEquals(1, legacy.mode);

        AudioSettings audio = AudioSettings.defaults();
        audio.mode = AudioSettings.MODE_REPLACE;
        audio.file = "/data/audio/x.mp3";
        audio.start = 12.5;
        audio.audioVolume = 70;
        DraftStore.save(draft, events, 7, 5, true, 2, audio, "live", true, 5, 2, 1, 0.5, true);
        DraftStore.Saved saved = DraftStore.load(draft);
        assertNotNull(saved);
        assertEquals(7, saved.before);
        assertEquals(5, saved.after);
        assertEquals(2, saved.mode);
        assertEquals("live", saved.exportFormat);
        assertTrue(saved.separate);
        assertEquals(5, saved.photoBefore);
        assertEquals(2, saved.photoAfter);
        assertEquals(1, saved.photoCoverHit);
        assertEquals(0.5, saved.photoCoverOffset, 1e-9);
        assertTrue(saved.photoCoverTouched);
        assertEquals(AudioSettings.MODE_REPLACE, saved.audio.mode);
        assertEquals("/data/audio/x.mp3", saved.audio.file);
        assertEquals(12.5, saved.audio.start, 1e-9);
        assertEquals(70, saved.audio.audioVolume);

        assertNull(DraftStore.load(new File(context.getFilesDir(), "missing.json")));
        java.nio.file.Files.write(draft.toPath(), "not json".getBytes());
        assertNull(DraftStore.load(draft));
    }

    @Test public void intervalsMergeSeparateAndClamp() {
        List<Hit> hits = Arrays.asList(
                new Hit(8.0, true, false),
                new Hit(16.0, false, false),
                new Hit(17.0, true, true),
                new Hit(20.0, true, false));
        List<double[]> merged = MainActivity.intervals(hits, 6, 3, 30.0, true);
        assertEquals(1, merged.size());
        assertEquals(2.0, merged.get(0)[0], 1e-9);
        assertEquals(23.0, merged.get(0)[1], 1e-9);

        List<double[]> separate = MainActivity.intervals(hits, 6, 3, 30.0, false);
        assertEquals(3, separate.size());
        assertEquals(2.0, separate.get(0)[0], 1e-9);
        assertEquals(11.0, separate.get(0)[1], 1e-9);
        assertEquals(11.0, separate.get(1)[0], 1e-9);
        assertEquals(20.0, separate.get(1)[1], 1e-9);
        assertEquals(14.0, separate.get(2)[0], 1e-9);
        assertEquals(23.0, separate.get(2)[1], 1e-9);

        // Design example: 6 hits (16, 42, 68, 96, 102, 140) at 160 s, 42 excluded -> 5 kept, merged 42 s.
        List<Hit> design = Arrays.asList(
                new Hit(16.0, true, false), new Hit(42.0, false, false), new Hit(68.0, true, false, "coarse"),
                new Hit(96.0, true, false), new Hit(102.0, true, false), new Hit(140.0, true, true, "manual"));
        List<double[]> designMerged = MainActivity.intervals(design, 6, 3, 160.0, true);
        double total = 0;
        for (double[] r : designMerged) total += r[1] - r[0];
        assertEquals(42.0, total, 1e-9);
        assertEquals(4, designMerged.size());
        List<double[]> designSeparate = MainActivity.intervals(design, 6, 3, 160.0, false);
        assertEquals(5, designSeparate.size());
        assertEquals(62.0, designSeparate.get(1)[0], 1e-9); // 01:02
        assertEquals(71.0, designSeparate.get(1)[1], 1e-9); // 01:11
        assertTrue(design.get(2).pending());
        assertFalse(design.get(0).pending());

        assertTrue(MainActivity.intervals(Arrays.asList(new Hit(5.0, false, false)), 6, 3, 30.0, true).isEmpty());
        assertEquals("00:00", MainActivity.stampSeconds(0));
        assertEquals("00:29", MainActivity.stampSeconds(29.9));
        assertEquals("01:02:03", MainActivity.stampSeconds(3723.4));
        assertEquals("10:00", MainActivity.stampMs(600000));
    }
}
