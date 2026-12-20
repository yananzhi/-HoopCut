package app.hoopcut.local;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Dynamic photo duration policy for the in-development build (P9 / P11). */
final class PhotoPolicy {
    /** In-development build configuration, not a universal platform limit. */
    static final double LIMIT_SECONDS = 30.0;
    static final String LIMIT_NOTE = "当前配置：单个动态照片 ≤ 30 秒（在研版配置，不是平台通用上限）。";

    static final class Piece {
        final String label;
        final double duration;
        Piece(String label, double duration) { this.label = label; this.duration = duration; }
    }

    static final class Issue {
        final String label;
        final double duration;
        Issue(String label, double duration) { this.label = label; this.duration = duration; }
    }

    static final class Check {
        final boolean ok;
        final double total;
        final double limit;
        final List<Issue> issues;
        Check(boolean ok, double total, double limit, List<Issue> issues) {
            this.ok = ok; this.total = total; this.limit = limit; this.issues = issues;
        }
    }

    private PhotoPolicy() {}

    static Check check(List<Piece> pieces) {
        List<Issue> issues = new ArrayList<>();
        double total = 0;
        for (Piece p : pieces) {
            total += p.duration;
            if (p.duration > LIMIT_SECONDS + 1e-6) issues.add(new Issue(p.label, p.duration));
        }
        return new Check(issues.isEmpty(), total, LIMIT_SECONDS, issues);
    }

    static String overTitle(Check check, boolean separate) {
        if (check.ok) return "检查通过 · 时长与声音符合当前配置";
        if (!separate) {
            return String.format(Locale.US, "%.0f 秒集锦超出当前配置（%d 秒）", check.total, (int) LIMIT_SECONDS);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < check.issues.size(); i++) {
            if (i > 0) sb.append("、");
            Issue it = check.issues.get(i);
            sb.append(String.format(Locale.US, "%s %.0f 秒", it.label, it.duration));
        }
        return sb.append(String.format(Locale.US, " 超出当前配置（%d 秒）", (int) LIMIT_SECONDS)).toString();
    }

    static String okText(List<Piece> pieces, Check check, boolean separate, String unit) {
        if (!check.ok) return "";
        String base;
        if (separate) {
            double min = Double.MAX_VALUE, max = 0;
            for (Piece p : pieces) { min = Math.min(min, p.duration); max = Math.max(max, p.duration); }
            if (pieces.isEmpty()) return "";
            String span = Math.abs(max - min) < 0.05
                    ? String.format(Locale.US, "每球 %.1f 秒", min)
                    : String.format(Locale.US, "每球 %.1f–%.1f 秒", min, max);
            base = String.format(Locale.US, "共 %d %s，%s，均未超过当前配置 %d 秒。", pieces.size(), unit, span, (int) LIMIT_SECONDS);
        } else {
            base = String.format(Locale.US, "合计 %.1f 秒，未超过当前配置 %d 秒。", check.total, (int) LIMIT_SECONDS);
        }
        return base + " 开发预览：仍需在目标相册验证动态、声音与封面，朋友圈发布不做承诺。";
    }

    /** Clamp a cover position inside a clip, avoiding the 0.3 s fade-to-black boundary. */
    static double clampCover(double local, double clipDuration) {
        if (clipDuration <= 0.1) return Math.max(0.0, clipDuration / 2.0);
        double lo = 0.02, hi = Math.max(0.02, clipDuration - 0.05);
        return Math.max(lo, Math.min(hi, local));
    }
}
