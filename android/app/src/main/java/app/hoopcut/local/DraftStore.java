package app.hoopcut.local;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;

/** Review draft persistence: events (with source), timings, export prefs, photo policy and audio. */
final class DraftStore {
    static final int BEFORE_MIN = 1, BEFORE_MAX = 15, BEFORE_DEFAULT = 6;
    static final int AFTER_MIN = 1, AFTER_MAX = 10, AFTER_DEFAULT = 3;
    static final int PHOTO_BEFORE_DEFAULT = 6, PHOTO_AFTER_DEFAULT = 3;

    static final class Saved {
        final List<Hit> events;
        final int before, after, mode;
        final boolean scanned;
        final AudioSettings audio;
        final String exportFormat;
        final boolean separate;
        final int photoBefore, photoAfter, photoCoverHit;
        final double photoCoverOffset;
        final boolean photoCoverTouched;

        Saved(List<Hit> events, int before, int after, boolean scanned, int mode) {
            this(events, before, after, scanned, mode, AudioSettings.defaults(), "mp4", false,
                    -1, -1, 0, 0.0, false);
        }

        Saved(List<Hit> events, int before, int after, boolean scanned, int mode,
              AudioSettings audio, String exportFormat, boolean separate,
              int photoBefore, int photoAfter, int photoCoverHit, double photoCoverOffset,
              boolean photoCoverTouched) {
            this.events = events;
            this.before = before;
            this.after = after;
            this.scanned = scanned;
            this.mode = mode;
            this.audio = audio == null ? AudioSettings.defaults() : audio;
            this.exportFormat = exportFormat == null ? "mp4" : exportFormat;
            this.separate = separate;
            this.photoBefore = photoBefore;
            this.photoAfter = photoAfter;
            this.photoCoverHit = photoCoverHit;
            this.photoCoverOffset = photoCoverOffset;
            this.photoCoverTouched = photoCoverTouched;
        }
    }

    private static File dir(Context context) {
        File dir = new File(context.getFilesDir(), "drafts");
        if (!dir.isDirectory()) dir.mkdirs();
        return dir;
    }

    static File fileFor(Context context, File video) {
        return new File(dir(context), key(video) + ".json");
    }

    static String key(File video) {
        String raw = video.getAbsolutePath() + ":" + video.length() + ":" + video.lastModified();
        return sha256(raw);
    }

    static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) out.append(String.format("%02x", b & 255));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void save(File draft, List<Hit> events, int before, int after, boolean scanned, int mode)
            throws IOException {
        save(draft, events, before, after, scanned, mode, AudioSettings.defaults(), "mp4", false,
                -1, -1, 0, 0.0, false);
    }

    static void save(File draft, List<Hit> events, int before, int after, boolean scanned, int mode,
                     AudioSettings audio, String exportFormat, boolean separate,
                     int photoBefore, int photoAfter, int photoCoverHit, double photoCoverOffset,
                     boolean photoCoverTouched) throws IOException {
        try {
            JSONObject root = new JSONObject();
            JSONArray array = new JSONArray();
            for (Hit hit : events) {
                JSONObject item = new JSONObject();
                item.put("time", hit.time);
                item.put("keep", hit.keep);
                if (hit.manual) item.put("manual", true);
                item.put("source", hit.source == null ? (hit.manual ? "manual" : "refined") : hit.source);
                array.put(item);
            }
            root.put("events", array);
            root.put("before", before);
            root.put("after", after);
            root.put("scanned", scanned);
            root.put("mode", mode);
            root.put("audio", (audio == null ? AudioSettings.defaults() : audio).toJson());
            root.put("export_format", exportFormat == null ? "mp4" : exportFormat);
            root.put("export_separate", separate);
            if (photoBefore > 0) root.put("photo_before", photoBefore);
            if (photoAfter > 0) root.put("photo_after", photoAfter);
            root.put("photo_cover_hit", Math.max(0, photoCoverHit));
            root.put("photo_cover_offset", Double.isFinite(photoCoverOffset) ? photoCoverOffset : 0.0);
            root.put("photo_cover_touched", photoCoverTouched);
            File part = new File(draft.getParentFile(), draft.getName() + ".part");
            try (FileOutputStream out = new FileOutputStream(part)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
                try { out.getFD().sync(); } catch (IOException ignored) {}
            }
            Files.move(part.toPath(), draft.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage(), e);
        }
    }

    /** Returns null when the draft cannot be used, mirroring the desktop app's tolerant reload. */
    static Saved load(File draft) {
        if (draft == null || !draft.isFile()) return null;
        try {
            String text = new String(Files.readAllBytes(draft.toPath()), StandardCharsets.UTF_8);
            JSONObject root = new JSONObject(text);
            int mode = Math.max(0, Math.min(2, root.optInt("mode", 0)));
            int before = Math.max(BEFORE_MIN, Math.min(BEFORE_MAX, root.optInt("before", BEFORE_DEFAULT)));
            int after = Math.max(AFTER_MIN, Math.min(AFTER_MAX, root.optInt("after", AFTER_DEFAULT)));
            boolean scanned = root.optBoolean("scanned", false);
            List<Hit> events = new ArrayList<>();
            JSONArray array = root.optJSONArray("events");
            if (array != null) {
                for (int i = 0; i < array.length(); i++) {
                    JSONObject item = array.optJSONObject(i);
                    if (item == null) continue;
                    double time = item.getDouble("time");
                    if (!Double.isFinite(time) || time < 0) continue;
                    boolean manual = item.optBoolean("manual", false);
                    String source = item.optString("source", manual ? "manual" : "refined");
                    if (!"coarse".equals(source) && !"manual".equals(source)) source = manual ? "manual" : "refined";
                    events.add(new Hit(time, item.optBoolean("keep", true), manual, source));
                }
            }
            events.sort((a, b) -> Double.compare(a.time, b.time));
            AudioSettings audio = AudioSettings.fromJson(root.optJSONObject("audio"));
            String fmt = root.optString("export_format", "mp4");
            if (!"mp4".equals(fmt) && !"webp".equals(fmt) && !"motion".equals(fmt) && !"live".equals(fmt)) fmt = "mp4";
            boolean separate = root.optBoolean("export_separate", false);
            int photoBefore = root.has("photo_before")
                    ? Math.max(BEFORE_MIN, Math.min(BEFORE_MAX, root.optInt("photo_before", BEFORE_DEFAULT))) : -1;
            int photoAfter = root.has("photo_after")
                    ? Math.max(AFTER_MIN, Math.min(AFTER_MAX, root.optInt("photo_after", AFTER_DEFAULT))) : -1;
            int coverHit = Math.max(0, root.optInt("photo_cover_hit", 0));
            double coverOffset = root.optDouble("photo_cover_offset", 0.0);
            if (!Double.isFinite(coverOffset)) coverOffset = 0.0;
            boolean coverTouched = root.optBoolean("photo_cover_touched", false);
            return new Saved(events, before, after, scanned, mode, audio, fmt, separate,
                    photoBefore, photoAfter, coverHit, coverOffset, coverTouched);
        } catch (Exception e) {
            return null;
        }
    }
}
