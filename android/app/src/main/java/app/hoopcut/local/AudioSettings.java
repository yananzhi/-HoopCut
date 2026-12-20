package app.hoopcut.local;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Custom audio configuration shared by MP4 / Live Photo / Motion Photo exports.
 * Mirrors audio_engine.py on the Windows side.
 */
final class AudioSettings {
    static final String MODE_ORIGINAL = "original";
    static final String MODE_MIX = "mix";
    static final String MODE_REPLACE = "replace";
    static final String KIND_MUSIC = "music";
    static final String KIND_VOICE = "voice";
    static final String SYNC_RESTART = "restart";
    static final String SYNC_SOURCE = "source";

    static final double FADE_SECONDS = 0.8;

    String mode = MODE_ORIGINAL;
    String file = null;
    double start = 0.0;
    double end = -1.0;
    double duration = 0.0;
    String kind = KIND_MUSIC;
    int originalVolume = 35;
    int audioVolume = 80;
    boolean fadeOut = true;
    boolean loop = false;
    String perHitSync = SYNC_RESTART;
    double syncSource = 0.0;

    static final class AudioException extends Exception {
        AudioException(String message) { super(message); }
    }

    static final class Plan {
        boolean active;
        boolean looped;
        boolean sourceSync;
        double lead;
        double take;
        double videoDuration;
        double audioStart;
        double audioEnd;
        double fade;
        double fadeStart;
        double gapLeading;
        double gapTrailing;
        String effectiveMode;
    }

    static AudioSettings defaults() {
        return new AudioSettings();
    }

    AudioSettings copy() {
        AudioSettings out = new AudioSettings();
        out.mode = mode;
        out.file = file;
        out.start = start;
        out.end = end;
        out.duration = duration;
        out.kind = kind;
        out.originalVolume = originalVolume;
        out.audioVolume = audioVolume;
        out.fadeOut = fadeOut;
        out.loop = loop;
        out.perHitSync = perHitSync;
        out.syncSource = syncSource;
        return out;
    }

    /** Clamp values and derive kind-dependent flags, like audio_engine.normalize. */
    AudioSettings normalized() {
        AudioSettings out = copy();
        if (!MODE_MIX.equals(out.mode) && !MODE_REPLACE.equals(out.mode)) out.mode = MODE_ORIGINAL;
        if (out.file != null) {
            out.file = out.file.trim();
            if (out.file.isEmpty()) out.file = null;
        }
        if (!Double.isFinite(out.start) || out.start < 0) out.start = 0.0;
        if (!Double.isFinite(out.end) || out.end <= 0) out.end = -1.0;
        if (!Double.isFinite(out.duration) || out.duration < 0) out.duration = 0.0;
        if (!KIND_VOICE.equals(out.kind)) out.kind = KIND_MUSIC;
        out.originalVolume = Math.max(0, Math.min(100, out.originalVolume));
        out.audioVolume = Math.max(0, Math.min(100, out.audioVolume));
        if (!KIND_MUSIC.equals(out.kind)) out.loop = false;
        if (!SYNC_SOURCE.equals(out.perHitSync)) out.perHitSync = SYNC_RESTART;
        if (!Double.isFinite(out.syncSource) || out.syncSource < 0) out.syncSource = 0.0;
        return out;
    }

    boolean usesCustom() {
        AudioSettings n = normalized();
        return !MODE_ORIGINAL.equals(n.mode) && n.file != null;
    }

    JSONObject toJson() {
        AudioSettings n = normalized();
        JSONObject o = new JSONObject();
        try {
            o.put("mode", n.mode);
            o.put("file", n.file == null ? JSONObject.NULL : n.file);
            o.put("start", n.start);
            o.put("end", n.end < 0 ? JSONObject.NULL : n.end);
            o.put("duration", n.duration);
            o.put("kind", n.kind);
            o.put("original_volume", n.originalVolume);
            o.put("audio_volume", n.audioVolume);
            o.put("fade_out", n.fadeOut);
            o.put("loop", n.loop);
            o.put("per_hit_sync", n.perHitSync);
            o.put("sync_source", n.syncSource);
        } catch (JSONException ignored) {}
        return o;
    }

    static AudioSettings fromJson(JSONObject o) {
        AudioSettings a = defaults();
        if (o == null) return a;
        a.mode = o.optString("mode", MODE_ORIGINAL);
        if (!o.isNull("file")) {
            String f = o.optString("file", "");
            a.file = f.isEmpty() ? null : f;
        }
        a.start = o.optDouble("start", 0.0);
        a.end = o.isNull("end") ? -1.0 : o.optDouble("end", -1.0);
        a.duration = o.optDouble("duration", 0.0);
        a.kind = o.optString("kind", KIND_MUSIC);
        a.originalVolume = o.optInt("original_volume", 35);
        a.audioVolume = o.optInt("audio_volume", 80);
        a.fadeOut = o.optBoolean("fade_out", true);
        a.loop = o.optBoolean("loop", false);
        a.perHitSync = o.optString("per_hit_sync", SYNC_RESTART);
        a.syncSource = o.optDouble("sync_source", 0.0);
        return a.normalized();
    }

    static String fmt(double seconds) {
        seconds = Math.max(0.0, seconds);
        long whole = (long) Math.floor(seconds + 1e-6);
        long h = whole / 3600, m = (whole % 3600) / 60, s = whole % 60;
        if (h > 0) return String.format(Locale.US, "%02d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    static String summary(AudioSettings settings, boolean hasOriginalAudio) {
        AudioSettings n = settings == null ? defaults() : settings.normalized();
        if (MODE_ORIGINAL.equals(n.mode)) return hasOriginalAudio ? "保留原声" : "原片无声";
        if (n.file == null) return "请选择音频";
        String name = new java.io.File(n.file).getName();
        if (MODE_MIX.equals(n.mode)) {
            return (hasOriginalAudio ? "与原声混合 · " : "添加音频 · ") + name;
        }
        return (hasOriginalAudio ? "替换原声 · " : "添加音频 · ") + name;
    }

    static boolean loopAllowed(AudioSettings settings, boolean separate) {
        AudioSettings n = settings.normalized();
        boolean sourceSync = separate && SYNC_SOURCE.equals(n.perHitSync);
        return KIND_MUSIC.equals(n.kind) && !sourceSync;
    }

    /** Work out where the imported audio lands in one exported piece. */
    static Plan planPiece(AudioSettings settings, boolean perHit, double sourceStart, double pieceDuration,
                          double audioDurationSec, boolean origHasAudio) throws AudioException {
        AudioSettings cfg = settings == null ? defaults() : settings.normalized();
        Plan plan = new Plan();
        plan.videoDuration = Math.max(0.0, pieceDuration);
        plan.effectiveMode = cfg.mode;
        if (MODE_MIX.equals(cfg.mode) && !origHasAudio) plan.effectiveMode = MODE_REPLACE;
        if (MODE_ORIGINAL.equals(cfg.mode) || cfg.file == null) return plan;
        if (pieceDuration <= 0 || audioDurationSec <= 0) return plan;
        double start = cfg.start;
        double end = cfg.end > 0 ? Math.min(cfg.end, audioDurationSec) : audioDurationSec;
        if (start >= end - 0.02) {
            throw new AudioException(String.format(Locale.US,
                    "音频起点（%s）超出可用音频（%s），请调整起点或改用原声。", fmt(start), fmt(audioDurationSec)));
        }
        boolean sourceSync = perHit && SYNC_SOURCE.equals(cfg.perHitSync);
        if (sourceSync) {
            double atZero = start + (sourceStart - cfg.syncSource);
            double low = Math.max(0.0, -atZero);
            double high = Math.min(pieceDuration, end - atZero);
            if (high <= low + 0.02) {
                throw new AudioException("所选音频没有覆盖这个片段，请检查对齐点或改用原声。");
            }
            plan.active = true;
            plan.sourceSync = true;
            plan.lead = low;
            plan.take = high - low;
            plan.audioStart = atZero + low;
            plan.audioEnd = atZero + high;
            plan.gapLeading = low;
            plan.gapTrailing = pieceDuration - high;
        } else {
            double available = end - start;
            boolean looped = cfg.loop && KIND_MUSIC.equals(cfg.kind) && available > 0.05;
            double take = looped ? pieceDuration : Math.min(pieceDuration, available);
            plan.active = true;
            plan.looped = looped;
            plan.lead = 0.0;
            plan.take = take;
            plan.audioStart = start;
            plan.audioEnd = looped ? end : start + take;
            plan.gapLeading = 0.0;
            plan.gapTrailing = pieceDuration - take;
        }
        if (plan.active && cfg.fadeOut && plan.take > 0.06) {
            plan.fade = Math.min(FADE_SECONDS, plan.take / 2.0);
            plan.fadeStart = plan.lead + plan.take - plan.fade;
        }
        return plan;
    }

    /** Warnings for the sound page (short audio, gaps in source sync, silent original). */
    static java.util.List<String> notes(AudioSettings settings, java.util.List<double[]> clips, boolean perHit,
                                        double audioDurationSec, boolean origHasAudio) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        AudioSettings cfg = settings == null ? defaults() : settings.normalized();
        if (MODE_ORIGINAL.equals(cfg.mode)) return out;
        if (!origHasAudio && MODE_MIX.equals(cfg.mode)) out.add("原片无声：混合将只写入导入音频，余段静音。");
        if (cfg.file == null || clips == null || clips.isEmpty() || audioDurationSec <= 0) return out;
        if (perHit) {
            if (SYNC_SOURCE.equals(cfg.perHitSync)) {
                java.util.ArrayList<String> gaps = new java.util.ArrayList<>();
                for (int i = 0; i < clips.size(); i++) {
                    double[] c = clips.get(i);
                    try {
                        Plan p = planPiece(cfg, true, c[0], c[1] - c[0], audioDurationSec, origHasAudio);
                        if (p.gapLeading > 0.05 || p.gapTrailing > 0.05) {
                            StringBuilder sb = new StringBuilder("第 " + (i + 1) + " 球");
                            if (p.gapLeading > 0.05) sb.append(String.format(Locale.US, "开头 %.1f 秒", p.gapLeading));
                            if (p.gapLeading > 0.05 && p.gapTrailing > 0.05) sb.append("、");
                            if (p.gapTrailing > 0.05) sb.append(String.format(Locale.US, "结尾 %.1f 秒", p.gapTrailing));
                            gaps.add(sb.append("无配音").toString());
                        }
                    } catch (AudioException e) {
                        gaps.add("第 " + (i + 1) + " 球完全无配音");
                    }
                }
                if (!gaps.isEmpty()) {
                    String tail = origHasAudio && MODE_MIX.equals(cfg.mode) ? "保留原声" : "静音";
                    out.add("同步空缺：" + String.join("；", gaps) + "（" + tail + "）。");
                }
            } else if (!clips.isEmpty()) {
                double[] first = clips.get(0);
                double need = first[1] - first[0];
                double avail = (cfg.end > 0 ? Math.min(cfg.end, audioDurationSec) : audioDurationSec) - cfg.start;
                if (avail < need - 0.05) {
                    String tail = origHasAudio && MODE_MIX.equals(cfg.mode) ? "保留原声" : "静音";
                    String extra = KIND_MUSIC.equals(cfg.kind) ? "可手动勾选循环。" : "";
                    out.add(String.format(Locale.US, "音频比片段短 %.1f 秒：不自动循环，余段%s；%s", need - avail, tail, extra));
                }
            }
            return out;
        }
        double total = 0;
        for (double[] c : clips) total += c[1] - c[0];
        double avail = (cfg.end > 0 ? Math.min(cfg.end, audioDurationSec) : audioDurationSec) - cfg.start;
        if (avail < total - 0.05) {
            if (cfg.loop && KIND_MUSIC.equals(cfg.kind)) {
                out.add("音频将在选定范围内循环，覆盖成片 " + fmt(total) + "。");
            } else {
                String tail = origHasAudio && MODE_MIX.equals(cfg.mode) ? "保留原声" : "静音";
                String extra = KIND_MUSIC.equals(cfg.kind) ? "可手动勾选循环。" : "";
                out.add(String.format(Locale.US, "音频比成片短 %.1f 秒：不自动循环，余段%s；%s", total - avail, tail, extra));
            }
        }
        return out;
    }
}
