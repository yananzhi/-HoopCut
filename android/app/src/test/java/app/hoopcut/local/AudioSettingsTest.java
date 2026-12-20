package app.hoopcut.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AudioSettingsTest {

    @Test public void normalizeClampsAndDropsVoiceLoop() {
        AudioSettings raw = new AudioSettings();
        raw.mode = AudioSettings.MODE_MIX;
        raw.file = "  /tmp/a.mp3 ";
        raw.start = -3;
        raw.originalVolume = 300;
        raw.audioVolume = -5;
        raw.kind = AudioSettings.KIND_VOICE;
        raw.loop = true;
        raw.perHitSync = "nonsense";
        AudioSettings n = raw.normalized();
        assertEquals(AudioSettings.MODE_MIX, n.mode);
        assertEquals("/tmp/a.mp3", n.file);
        assertEquals(0.0, n.start, 1e-9);
        assertEquals(100, n.originalVolume);
        assertEquals(0, n.audioVolume);
        assertFalse(n.loop);
        assertEquals(AudioSettings.SYNC_RESTART, n.perHitSync);
        assertTrue(n.usesCustom());
        assertEquals("original", AudioSettings.defaults().mode);
    }

    @Test public void mergedShortAudioKeepsTailGapAndFades() throws Exception {
        AudioSettings cfg = new AudioSettings();
        cfg.mode = AudioSettings.MODE_REPLACE;
        cfg.file = "a.wav";
        cfg.start = 1.0;
        AudioSettings.Plan plan = AudioSettings.planPiece(cfg, false, 0, 9.0, 4.0, true);
        assertTrue(plan.active);
        assertFalse(plan.looped);
        assertEquals(3.0, plan.take, 1e-9);
        assertEquals(6.0, plan.gapTrailing, 1e-9);
        assertEquals(0.8, plan.fade, 1e-9);
        assertEquals(2.2, plan.fadeStart, 1e-9);
    }

    @Test public void musicLoopFillsPieceAndVoiceLoopIgnored() throws Exception {
        AudioSettings cfg = new AudioSettings();
        cfg.mode = AudioSettings.MODE_MIX;
        cfg.file = "a.wav";
        cfg.start = 1.0;
        cfg.end = 2.5;
        cfg.loop = true;
        AudioSettings.Plan plan = AudioSettings.planPiece(cfg, false, 0, 9.0, 4.0, true);
        assertTrue(plan.looped);
        assertEquals(9.0, plan.take, 1e-9);
        assertEquals(0.0, plan.gapTrailing, 1e-9);

        cfg.kind = AudioSettings.KIND_VOICE;
        AudioSettings.Plan voice = AudioSettings.planPiece(cfg, false, 0, 9.0, 4.0, true);
        assertFalse(voice.looped);
        assertEquals(1.5, voice.take, 1e-9);
        assertFalse(AudioSettings.loopAllowed(cfg, false));
    }

    @Test public void startBeyondAudioThrows() {
        AudioSettings cfg = new AudioSettings();
        cfg.mode = AudioSettings.MODE_REPLACE;
        cfg.file = "a.wav";
        cfg.start = 5.0;
        try {
            AudioSettings.planPiece(cfg, false, 0, 9.0, 4.0, true);
            fail("expected AudioException");
        } catch (AudioSettings.AudioException e) {
            assertTrue(e.getMessage().contains("音频起点"));
        }
    }

    @Test public void perHitSourceSyncLeadingTrailingAndNoOverlap() throws Exception {
        AudioSettings cfg = new AudioSettings();
        cfg.mode = AudioSettings.MODE_MIX;
        cfg.file = "a.wav";
        cfg.start = 0.0;
        cfg.perHitSync = AudioSettings.SYNC_SOURCE;
        cfg.syncSource = 10.0;
        // source 10 s aligns with audio 0 s; clip [8, 13] begins 2 s before audio exists
        AudioSettings.Plan p1 = AudioSettings.planPiece(cfg, true, 8.0, 5.0, 20.0, true);
        assertTrue(p1.sourceSync);
        assertEquals(2.0, p1.gapLeading, 1e-9);
        assertEquals(3.0, p1.take, 1e-9);
        assertEquals(0.0, p1.audioStart, 1e-9);
        assertEquals(3.0, p1.audioEnd, 1e-9);
        AudioSettings.Plan p2 = AudioSettings.planPiece(cfg, true, 12.0, 4.0, 20.0, true);
        assertEquals(0.0, p2.gapLeading, 1e-9);
        assertEquals(2.0, p2.audioStart, 1e-9);
        assertEquals(4.0, p2.take, 1e-9);
        // clip ends before sync point, audio 1 s long -> trailing gap
        AudioSettings.Plan p3 = AudioSettings.planPiece(cfg, true, 8.0, 4.0, 1.0, true);
        assertEquals(2.0, p3.gapLeading, 1e-9);
        assertEquals(1.0, p3.take, 1e-9);
        assertEquals(1.0, p3.gapTrailing, 1e-9);
        // no overlap at all
        try {
            AudioSettings.planPiece(cfg, true, 21.0, 5.0, 10.0, true);
            fail("expected no-overlap error");
        } catch (AudioSettings.AudioException e) {
            assertTrue(e.getMessage().contains("没有覆盖"));
        }
    }

    @Test public void silentOriginalMakesMixEffectiveReplace() throws Exception {
        AudioSettings cfg = new AudioSettings();
        cfg.mode = AudioSettings.MODE_MIX;
        cfg.file = "a.wav";
        AudioSettings.Plan plan = AudioSettings.planPiece(cfg, false, 0, 4.0, 10.0, false);
        assertEquals(AudioSettings.MODE_REPLACE, plan.effectiveMode);
    }

    @Test public void notesCoverShortAudioAndSyncGaps() {
        AudioSettings cfg = new AudioSettings();
        cfg.mode = AudioSettings.MODE_REPLACE;
        cfg.file = "a.wav";
        cfg.start = 0;
        List<String> notes = AudioSettings.notes(cfg, Arrays.asList(new double[]{0, 9}), false, 4.0, true);
        assertTrue(notes.toString(), notes.get(0).contains("不自动循环"));
        cfg.loop = true;
        notes = AudioSettings.notes(cfg, Arrays.asList(new double[]{0, 9}), false, 4.0, true);
        assertTrue(notes.toString(), notes.get(0).contains("循环"));

        AudioSettings cfg2 = new AudioSettings();
        cfg2.mode = AudioSettings.MODE_REPLACE;
        cfg2.file = "a.wav";
        cfg2.perHitSync = AudioSettings.SYNC_SOURCE;
        cfg2.syncSource = 3.0;
        cfg2.start = 0;
        List<String> gaps = AudioSettings.notes(cfg2, Arrays.asList(new double[]{0, 2}, new double[]{12, 13.5}), true, 10.0, true);
        assertTrue(gaps.toString(), gaps.get(0).contains("第 1 球完全无配音"));
        assertTrue(gaps.toString(), gaps.get(0).contains("第 2 球结尾 0.5 秒无配音"));
    }

    @Test public void jsonRoundTripAndSummary() {
        AudioSettings cfg = new AudioSettings();
        cfg.mode = AudioSettings.MODE_MIX;
        cfg.file = "music/球场节拍.m4a";
        cfg.start = 12.0;
        cfg.end = 30.0;
        cfg.duration = 30.0;
        cfg.originalVolume = 35;
        cfg.audioVolume = 80;
        cfg.loop = true;
        cfg.perHitSync = AudioSettings.SYNC_SOURCE;
        cfg.syncSource = 7.5;
        AudioSettings back = AudioSettings.fromJson(cfg.toJson());
        assertEquals(cfg.mode, back.mode);
        assertEquals(cfg.file, back.file);
        assertEquals(12.0, back.start, 1e-9);
        assertEquals(30.0, back.end, 1e-9);
        assertEquals(35, back.originalVolume);
        assertEquals(80, back.audioVolume);
        assertTrue(back.fadeOut);
        assertEquals(AudioSettings.SYNC_SOURCE, back.perHitSync);
        assertEquals(7.5, back.syncSource, 1e-9);
        assertEquals("与原声混合 · 球场节拍.m4a", AudioSettings.summary(back, true));
        back.mode = AudioSettings.MODE_REPLACE;
        assertEquals("添加音频 · 球场节拍.m4a", AudioSettings.summary(back, false));
        back.mode = AudioSettings.MODE_ORIGINAL;
        assertEquals("原片无声", AudioSettings.summary(back, false));
        assertEquals("保留原声", AudioSettings.summary(back, true));
    }
}
