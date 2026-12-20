package app.hoopcut.local;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Pure-Java Apple Live Photo pair writer. Ported and adapted from efella/LivePhoto's
 * web/livephoto.js (MIT, Copyright (c) 2026 efella), adding standard EXIF completeness tags.
 *
 * <p>The JPEG gets an ExifIFD Apple MakerNote with tag 0x0011 (ContentIdentifier, 1568-byte
 * padded). The MP4/MOV from Media3 Transformer is rewritten into a QuickTime-flavored MOV
 * (ftyp "qt  ") without touching H.264/AAC samples: all existing tracks and audio chunks are
 * preserved, chunk offsets are relocated, moov/meta receives
 * com.apple.quicktime.content.identifier, and a timed mebx metadata track carrying
 * com.apple.quicktime.still-image-time is appended.
 */
final class LivePhotoPackager {
    static final int MAKERNOTE_SIZE = 1568;
    private static final byte[] STILL_SAMPLE = new byte[]{0, 0, 0, 9, 0, 0, 0, 1, (byte) 0xff};
    private static final byte[] STILL_TIME_KEY = ascii("com.apple.quicktime.still-image-time");
    private static final byte[] CONTENT_ID_KEY = ascii("com.apple.quicktime.content.identifier");
    private static final byte[] CREATION_DATE_KEY = ascii("com.apple.quicktime.creationdate");

    private LivePhotoPackager() {}

    static String newAssetId() {
        return UUID.randomUUID().toString().toUpperCase(Locale.US);
    }

    // ------------------------------------------------------------------ public API

    /** Returns a copy of the JPEG with an Apple MakerNote carrying ContentIdentifier = contentId. */
    static byte[] addLivePhotoExif(byte[] jpeg, String contentId, Date when) throws IOException {
        String id = canonicalId(contentId);
        int[] size = jpegDimensions(jpeg);
        byte[] payload = buildExif(id, when == null ? new Date() : when, size[0], size[1]);
        if (payload.length + 2 > 0xFFFF) throw new IOException("EXIF 数据过大");
        int pos = 2;
        // Replace leading APP0/APP1 segments (same behavior as the reference writer).
        while (pos + 4 <= jpeg.length && (jpeg[pos] & 0xff) == 0xff
                && ((jpeg[pos + 1] & 0xff) == 0xE0 || (jpeg[pos + 1] & 0xff) == 0xE1)) {
            int length = ((jpeg[pos + 2] & 0xff) << 8) | (jpeg[pos + 3] & 0xff);
            if (length < 2 || pos + 2 + length > jpeg.length) break;
            pos += 2 + length;
        }
        byte[] app1 = new byte[4 + payload.length];
        app1[0] = (byte) 0xff;
        app1[1] = (byte) 0xe1;
        app1[2] = (byte) ((payload.length + 2) >>> 8);
        app1[3] = (byte) (payload.length + 2);
        System.arraycopy(payload, 0, app1, 4, payload.length);
        ByteArrayOutputStream out = new ByteArrayOutputStream(jpeg.length + app1.length);
        out.write(0xff);
        out.write(0xd8);
        out.write(app1, 0, app1.length);
        out.write(jpeg, pos, jpeg.length - pos);
        return out.toByteArray();
    }

    /**
     * Builds the paired MOV from an MP4/MOV byte array. Samples, audio, and all existing tracks
     * are kept; only the container layout and metadata tracks change.
     */
    static byte[] buildLivePhotoMovie(byte[] input, String contentId, double stillTimeSeconds,
                                      Date when) throws IOException {
        String id = canonicalId(contentId);
        List<Box> top = readBoxes(input, 0, input.length);
        Box moov = null;
        for (Box box : top) if ("moov".equals(box.type)) { moov = box; break; }
        if (moov == null) throw new IOException("视频缺少 moov 容器");
        VideoInfo info = readVideoInfo(input, moov);
        double duration = info.timescale > 0 ? (double) info.duration / info.timescale : 0.0;
        double stillTime = stillTimeSeconds >= 0 ? stillTimeSeconds : duration / 2.0;
        stillTime = Math.max(0.0, Math.min(stillTime, Math.max(0.0, duration - 0.05)));

        byte[] ftyp = box("ftyp", ascii("qt  "), u32(0x20050300L), ascii("qt  "));
        byte[] wide = box("wide");
        int pos = ftyp.length + wide.length;
        List<KeptBox> kept = new ArrayList<>();
        for (Box box : top) {
            if ("ftyp".equals(box.type) || "moov".equals(box.type)) continue;
            KeptBox item = new KeptBox(box, pos - box.start);
            kept.add(item);
            pos += box.end - box.start;
        }
        byte[] extraMdat = box("mdat", STILL_SAMPLE);
        long sampleOffset = (long) pos + 8L;
        if (sampleOffset > 0xFFFFFFFFL) throw new IOException("视频超过 4GB，无法写入 Live Photo");

        ByteArrayOutputStream parts = new ByteArrayOutputStream();
        int nextId = 0;
        int maxId = 0;
        boolean mvhdSeen = false;
        for (Box child : readBoxes(input, moov.payload, moov.end)) {
            if ("trak".equals(child.type)) {
                Box tkhd = child(input, child, "tkhd");
                int trackId = tkhd == null ? 0 : readTrackId(input, tkhd);
                maxId = Math.max(maxId, trackId);
                if (contains(input, child.start, child.end, STILL_TIME_KEY)) continue;
                byte[] track = Arrays.copyOfRange(input, child.start, child.end);
                if (tkhd != null) track[(tkhd.start - child.start) + 11] |= 0x0f;
                Box stbl = path(input, child, "mdia", "minf", "stbl");
                if (stbl != null) {
                    Box co = child(input, stbl, "stco");
                    if (co == null) co = child(input, stbl, "co64");
                    if (co != null) relocateChunkOffsets(input, child, co, track, kept);
                }
                parts.write(track, 0, track.length);
            } else if ("mvhd".equals(child.type)) {
                Box mvhd = child;
                nextId = (int) readU32(input, mvhd.payload + (input[mvhd.payload] == 1 ? 108 : 96));
                mvhdSeen = true;
            } else if ("udta".equals(child.type) || "meta".equals(child.type)) {
                // Drop old metadata; rebuilt mdta meta is appended below.
            } else {
                parts.write(input, child.start, child.end - child.start);
            }
        }
        if (!mvhdSeen) throw new IOException("视频缺少 mvhd 容器");
        Box mvhd = child(input, moov, "mvhd");
        int trackId = Math.max(nextId, maxId + 1);
        byte[] newMvhd = Arrays.copyOfRange(input, mvhd.start, mvhd.end);
        int nextIdRel = mvhd.payload - mvhd.start + (input[mvhd.payload] == 1 ? 108 : 96);
        putU32(newMvhd, nextIdRel, trackId + 1);

        byte[] meta = mdtaMeta(new byte[][]{CONTENT_ID_KEY, CREATION_DATE_KEY},
                new String[]{id, isoDate(when == null ? new Date() : when)});
        byte[] timedTrack = stillImageTimeTrack(trackId, info.videoTrackId, info.timescale,
                stillTime, sampleOffset);
        ByteArrayOutputStream moovPayload = new ByteArrayOutputStream();
        moovPayload.write(newMvhd, 0, newMvhd.length);
        byte[] originalParts = parts.toByteArray();
        moovPayload.write(originalParts, 0, originalParts.length);
        moovPayload.write(meta, 0, meta.length);
        moovPayload.write(timedTrack, 0, timedTrack.length);
        byte[] newMoov = box("moov", moovPayload.toByteArray());

        ByteArrayOutputStream output = new ByteArrayOutputStream(
                ftyp.length + wide.length + (pos - ftyp.length - wide.length) + extraMdat.length + newMoov.length + 16);
        output.write(ftyp, 0, ftyp.length);
        output.write(wide, 0, wide.length);
        for (KeptBox item : kept) output.write(input, item.box.start, item.box.end - item.box.start);
        output.write(extraMdat, 0, extraMdat.length);
        output.write(newMoov, 0, newMoov.length);
        return output.toByteArray();
    }

    // ------------------------------------------------------------------ EXIF / Apple MakerNote

    private static String canonicalId(String value) throws IOException {
        try {
            return UUID.fromString(value).toString().toUpperCase(Locale.US);
        } catch (RuntimeException e) {
            throw new IOException("Apple 资产标识不是标准 UUID", e);
        }
    }

    private static byte[] buildAppleMakerNote(String contentId) throws IOException {
        byte[] header = concat(asciiRaw("Apple iOS\0"), new byte[]{0, 1}, ascii("MM"));
        byte[] id = concat(asciiRaw(contentId), new byte[]{0});
        List<IfdEntry> entries = new ArrayList<>();
        entries.add(new IfdEntry(0x0001, 9, 1, i32(11)));
        entries.add(new IfdEntry(0x0011, 2, id.length, id));
        byte[] note = concat(header, ifd(entries, header.length));
        if (note.length > MAKERNOTE_SIZE) throw new IOException("Apple MakerNote 过大");
        byte[] padded = new byte[MAKERNOTE_SIZE];
        System.arraycopy(note, 0, padded, 0, note.length);
        return padded;
    }

    private static byte[] buildExif(String contentId, Date when, int width, int height) throws IOException {
        if (width <= 0 || height <= 0) throw new IOException("JPEG 尺寸无效");
        byte[] note = buildAppleMakerNote(contentId);
        SimpleDateFormat format = new SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US);
        byte[] dt = concat(asciiRaw(format.format(when)), new byte[]{0});
        byte[] make = concat(asciiRaw("Apple"), new byte[]{0});
        byte[] soft = concat(asciiRaw("HoopCut"), new byte[]{0});

        List<IfdEntry> probe = new ArrayList<>();
        probe.add(new IfdEntry(0x010f, 2, make.length, make));
        probe.add(new IfdEntry(0x0131, 2, soft.length, soft));
        probe.add(new IfdEntry(0x0213, 3, 1, u16(1)));
        probe.add(new IfdEntry(0x8769, 4, 1, new byte[4]));
        int exifOffset = 8 + ifd(probe, 8).length;
        exifOffset += exifOffset % 2;

        List<IfdEntry> ifd0 = new ArrayList<>();
        ifd0.add(new IfdEntry(0x010f, 2, make.length, make));
        ifd0.add(new IfdEntry(0x0131, 2, soft.length, soft));
        ifd0.add(new IfdEntry(0x0213, 3, 1, u16(1)));
        ifd0.add(new IfdEntry(0x8769, 4, 1, u32(exifOffset)));
        byte[] ifd0Bytes = ifd(ifd0, 8);
        byte[] paddedIfd0 = new byte[exifOffset - 8];
        System.arraycopy(ifd0Bytes, 0, paddedIfd0, 0, ifd0Bytes.length);

        List<IfdEntry> exif = new ArrayList<>();
        exif.add(new IfdEntry(0x9000, 7, 4, ascii("0232")));
        exif.add(new IfdEntry(0x9003, 2, dt.length, dt));
        exif.add(new IfdEntry(0x9004, 2, dt.length, dt));
        exif.add(new IfdEntry(0x9101, 7, 4, new byte[]{1, 2, 3, 0}));
        exif.add(new IfdEntry(0xa001, 3, 1, u16(1)));
        exif.add(new IfdEntry(0xa002, 4, 1, u32(width)));
        exif.add(new IfdEntry(0xa003, 4, 1, u32(height)));
        exif.add(new IfdEntry(0x927c, 7, note.length, note));
        byte[] exifBytes = ifd(exif, exifOffset);
        return concat(asciiRaw("Exif\0\0"), new byte[]{'M', 'M', 0, 42}, u32(8),
                paddedIfd0, exifBytes);
    }

    private static final class IfdEntry {
        final int tag, type, count;
        final byte[] raw;

        IfdEntry(int tag, int type, int count, byte[] raw) {
            this.tag = tag;
            this.type = type;
            this.count = count;
            this.raw = raw;
        }
    }

    private static byte[] ifd(List<IfdEntry> source, int ifdOffset) {
        List<IfdEntry> entries = new ArrayList<>(source);
        entries.sort(Comparator.comparingInt(e -> e.tag));
        int dataStart = ifdOffset + 2 + 12 * entries.size() + 4;
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        head.write(entries.size() >>> 8);
        head.write(entries.size());
        int dataLen = 0;
        for (IfdEntry e : entries) {
            head.write(e.tag >>> 8);
            head.write(e.tag);
            head.write(e.type >>> 8);
            head.write(e.type);
            writeU32(head, e.count);
            if (e.raw.length <= 4) {
                byte[] inline = new byte[4];
                System.arraycopy(e.raw, 0, inline, 0, e.raw.length);
                head.write(inline, 0, 4);
            } else {
                if (((dataStart + dataLen) & 1) != 0) {
                    data.write(0);
                    dataLen++;
                }
                writeU32(head, dataStart + dataLen);
                data.write(e.raw, 0, e.raw.length);
                dataLen += e.raw.length;
            }
        }
        writeU32(head, 0);
        byte[] headBytes = head.toByteArray();
        byte[] dataBytes = data.toByteArray();
        byte[] result = new byte[headBytes.length + dataBytes.length];
        System.arraycopy(headBytes, 0, result, 0, headBytes.length);
        System.arraycopy(dataBytes, 0, result, headBytes.length, dataBytes.length);
        return result;
    }

    private static int[] jpegDimensions(byte[] jpeg) throws IOException {
        if (jpeg.length < 4 || (jpeg[0] & 0xff) != 0xff || (jpeg[1] & 0xff) != 0xd8) {
            throw new IOException("封面不是有效的 JPEG 图片");
        }
        int pos = 2;
        while (pos + 4 <= jpeg.length) {
            if ((jpeg[pos] & 0xff) != 0xff) throw new IOException("JPEG 分段结构无效");
            while (pos < jpeg.length && (jpeg[pos] & 0xff) == 0xff) pos++;
            if (pos >= jpeg.length) break;
            int marker = jpeg[pos++] & 0xff;
            if (marker == 0xd8 || marker == 0xd9 || (marker >= 0xd0 && marker <= 0xd7)) continue;
            if (pos + 2 > jpeg.length) break;
            int length = ((jpeg[pos] & 0xff) << 8) | (jpeg[pos + 1] & 0xff);
            if (length < 2) throw new IOException("JPEG 分段长度无效");
            boolean sof = marker == 0xc0 || marker == 0xc1 || marker == 0xc2 || marker == 0xc3
                    || marker == 0xc5 || marker == 0xc6 || marker == 0xc7
                    || marker == 0xc9 || marker == 0xca || marker == 0xcb
                    || marker == 0xcd || marker == 0xce || marker == 0xcf;
            if (sof && pos + 7 <= jpeg.length) {
                int height = ((jpeg[pos + 3] & 0xff) << 8) | (jpeg[pos + 4] & 0xff);
                int width = ((jpeg[pos + 5] & 0xff) << 8) | (jpeg[pos + 6] & 0xff);
                if (width > 0 && height > 0) return new int[]{width, height};
            }
            if (marker == 0xda) break;
            pos += length;
        }
        throw new IOException("无法读取封面 JPEG 的尺寸");
    }

    // ------------------------------------------------------------------ MOV boxes

    private static final class Box {
        final String type;
        final int start, payload, end;

        Box(String type, int start, int payload, int end) {
            this.type = type;
            this.start = start;
            this.payload = payload;
            this.end = end;
        }
    }

    private static final class KeptBox {
        final Box box;
        final int delta;

        KeptBox(Box box, int delta) {
            this.box = box;
            this.delta = delta;
        }
    }

    private static final class VideoInfo {
        int timescale, videoTrackId;
        long duration;
        String codec;
    }

    private static List<Box> readBoxes(byte[] data, int start, int end) throws IOException {
        List<Box> result = new ArrayList<>();
        int pos = start;
        while (pos + 8 <= end) {
            long size = readU32(data, pos);
            int header = 8;
            if (size == 1) {
                if (pos + 16 > end) throw new IOException("视频 box 头部不完整");
                size = readU64(data, pos + 8);
                header = 16;
            } else if (size == 0) {
                size = end - pos;
            }
            if (size < header || pos + size > end) {
                throw new IOException("视频容器 box 损坏: " + new String(data, pos + 4, 4, StandardCharsets.ISO_8859_1));
            }
            String type = new String(data, pos + 4, 4, StandardCharsets.ISO_8859_1);
            result.add(new Box(type, pos, pos + header, pos + (int) size));
            pos += (int) size;
        }
        if (pos != end) throw new IOException("视频容器 box 长度不完整");
        return result;
    }

    private static Box child(byte[] data, Box parent, String type) throws IOException {
        for (Box box : readBoxes(data, parent.payload, parent.end)) {
            if (type.equals(box.type)) return box;
        }
        return null;
    }

    private static Box path(byte[] data, Box parent, String... types) throws IOException {
        Box current = parent;
        for (String type : types) {
            if (current == null) return null;
            current = child(data, current, type);
        }
        return current;
    }

    private static int readTrackId(byte[] data, Box tkhd) {
        int version = data[tkhd.payload] & 0xff;
        return (int) readU32(data, tkhd.payload + (version == 1 ? 20 : 12));
    }

    private static VideoInfo readVideoInfo(byte[] data, Box moov) throws IOException {
        Box mvhd = child(data, moov, "mvhd");
        if (mvhd == null) throw new IOException("视频缺少 mvhd 容器");
        int version = data[mvhd.payload] & 0xff;
        VideoInfo info = new VideoInfo();
        info.timescale = (int) readU32(data, mvhd.payload + (version == 1 ? 20 : 12));
        info.duration = version == 1 ? readU64(data, mvhd.payload + 24)
                : readU32(data, mvhd.payload + 16);
        for (Box track : readBoxes(data, moov.payload, moov.end)) {
            if (!"trak".equals(track.type)) continue;
            Box hdlr = path(data, track, "mdia", "hdlr");
            if (hdlr == null || hdlr.payload + 12 > hdlr.end) continue;
            if (!"vide".equals(new String(data, hdlr.payload + 8, 4, StandardCharsets.ISO_8859_1))) continue;
            Box tkhd = child(data, track, "tkhd");
            info.videoTrackId = tkhd == null ? 0 : readTrackId(data, tkhd);
            Box stsd = path(data, track, "mdia", "minf", "stbl", "stsd");
            info.codec = stsd != null && stsd.payload + 16 <= stsd.end
                    ? new String(data, stsd.payload + 12, 4, StandardCharsets.ISO_8859_1) : null;
            break;
        }
        if (info.videoTrackId <= 0) throw new IOException("视频缺少可用的视频轨");
        if (!"avc1".equals(info.codec) && !"hvc1".equals(info.codec)) {
            throw new IOException("仅支持 H.264 (avc1) 或 HEVC (hvc1) 视频，当前为 " + info.codec);
        }
        return info;
    }

    private static void relocateChunkOffsets(byte[] input, Box trak, Box co, byte[] trackCopy,
                                             List<KeptBox> kept) throws IOException {
        int version = input[co.payload] & 0xff;
        if (version != 0) throw new IOException("不支持的 chunk offset 版本");
        long count = readU32(input, co.payload + 4);
        boolean wide = "co64".equals(co.type);
        int entryBytes = wide ? 8 : 4;
        int base = co.payload + 8 - trak.start;
        for (int i = 0; i < count; i++) {
            int rel = base + i * entryBytes;
            if (co.payload + 8 + (i + 1) * entryBytes > co.end) throw new IOException("chunk offset 表不完整");
            long oldOffset = wide ? readU64(input, co.payload + 8 + i * entryBytes)
                    : readU32(input, co.payload + 8 + i * entryBytes);
            long newOffset = relocate(kept, oldOffset);
            if (wide) {
                putU64(trackCopy, rel, newOffset);
            } else {
                if (newOffset > 0xFFFFFFFFL) throw new IOException("视频过大，无法写入 32 位偏移");
                putU32(trackCopy, rel, newOffset);
            }
        }
    }

    private static long relocate(List<KeptBox> kept, long offset) throws IOException {
        for (KeptBox item : kept) {
            if (offset >= item.box.start && offset < item.box.end) return offset + item.delta;
        }
        throw new IOException("视频采样数据不在媒体盒中");
    }

    private static byte[] mdtaMeta(byte[][] keys, String[] values) {
        byte[] hdlr = fullBox("hdlr", 0, 0, concat(u32(0), ascii("mdta"), new byte[12], new byte[]{0}));
        ByteArrayOutputStream keyPayload = new ByteArrayOutputStream();
        writeU32(keyPayload, keys.length);
        for (byte[] key : keys) {
            writeU32(keyPayload, 8L + key.length);
            byte[] entry = concat(ascii("mdta"), key);
            keyPayload.write(entry, 0, entry.length);
        }
        byte[] keysBox = box("keys", fullBoxPayload(0, 0, keyPayload.toByteArray()));
        ByteArrayOutputStream items = new ByteArrayOutputStream();
        for (int i = 0; i < values.length; i++) {
            byte[] value = values[i].getBytes(StandardCharsets.UTF_8);
            byte[] dataBox = box("data", concat(u32(1), u32(0), value));
            byte[] item = boxWithType(u32(i + 1), dataBox);
            items.write(item, 0, item.length);
        }
        return box("meta", concat(hdlr, keysBox, box("ilst", items.toByteArray())));
    }

    private static byte[] stillImageTimeTrack(int trackId, int videoTrackId, int movieTs,
                                              double stillTime, long chunkOffset) {
        final int mediaTs = 600, sampleDur = 1;
        long stillMts = Math.max(0, Math.round(stillTime * movieTs));
        long sampleMts = Math.max(1, Math.round((double) sampleDur / mediaTs * movieTs));
        byte[] matrix = concat(u32(0x10000), u32(0), u32(0), u32(0), u32(0x10000), u32(0),
                u32(0), u32(0), u32(0x40000000));
        byte[] tkhd = fullBox("tkhd", 0, 0x0f, concat(
                u32(0), u32(0), u32(trackId), u32(0), u32(stillMts + sampleMts),
                new byte[8], new byte[8], matrix, u32(0), u32(0)));
        byte[] tref = box("tref", box("cdsc", u32(videoTrackId)));
        ByteArrayOutputStream edits = new ByteArrayOutputStream();
        int editCount = 0;
        if (stillMts > 0) {
            writeBytes(edits, concat(u32(stillMts), i32(-1), u32(0x10000)));
            editCount++;
        }
        writeBytes(edits, concat(u32(sampleMts), i32(0), u32(0x10000)));
        editCount++;
        byte[] elst = fullBox("elst", 0, 0, concat(u32(editCount), edits.toByteArray()));
        byte[] edts = box("edts", elst);
        byte[] mdhd = fullBox("mdhd", 0, 0, concat(
                u32(0), u32(0), u32(mediaTs), u32(sampleDur), u16(0x55c4), u16(0)));
        byte[] hdlr = fullBox("hdlr", 0, 0, concat(ascii("mhlrmeta"), new byte[12], new byte[]{0}));
        byte[] gmhd = box("gmhd", fullBox("gmin", 0, 0, concat(
                u16(0x40), u16(0x8000), u16(0x8000), u16(0x8000), u16(0), u16(0))));
        byte[] dinf = box("dinf", fullBox("dref", 0, 0, concat(
                u32(1), fullBox("alis", 0, 1))));
        byte[] keyEntry = boxWithType(u32(1), concat(
                box("keyd", concat(ascii("mdta"), ascii("com.apple.quicktime.still-image-time"))),
                box("dtyp", concat(u32(0), u32(65)))));
        byte[] mebx = box("mebx", concat(new byte[6], u16(1), box("keys", keyEntry)));
        byte[] stco = chunkOffset <= 0xFFFFFFFFL
                ? fullBox("stco", 0, 0, concat(u32(1), u32(chunkOffset)))
                : fullBox("co64", 0, 0, concat(u32(1), u64(chunkOffset)));
        byte[] stbl = box("stbl", concat(
                fullBox("stsd", 0, 0, concat(u32(1), mebx)),
                fullBox("stts", 0, 0, concat(u32(1), u32(1), u32(sampleDur))),
                fullBox("stsc", 0, 0, concat(u32(1), u32(1), u32(1), u32(1))),
                fullBox("stsz", 0, 0, concat(u32(0), u32(1), u32(9))),
                stco));
        byte[] mdia = box("mdia", concat(mdhd, hdlr, box("minf", concat(gmhd, dinf, stbl))));
        return box("trak", concat(tkhd, edts, tref, mdia));
    }

    // ------------------------------------------------------------------ byte utilities

    private static byte[] fullBox(String type, int version, int flags, byte[]... parts) {
        return box(type, fullBoxPayload(version, flags, concat(parts)));
    }

    private static byte[] fullBoxPayload(int version, int flags, byte[] payload) {
        return concat(u32(((long) version << 24) | (flags & 0xFFFFFFL)), payload);
    }

    private static byte[] box(String type, byte[]... parts) {
        return boxWithType(ascii(type), parts);
    }

    private static byte[] boxWithType(byte[] type, byte[]... parts) {
        byte[] payload = concat(parts);
        ByteArrayOutputStream out = new ByteArrayOutputStream(8 + payload.length);
        writeU32(out, 8 + payload.length);
        writeBytes(out, type);
        writeBytes(out, payload);
        return out.toByteArray();
    }

    private static void writeBytes(ByteArrayOutputStream out, byte[] bytes) {
        out.write(bytes, 0, bytes.length);
    }

    private static void writeU32(ByteArrayOutputStream out, long value) {
        out.write((int) ((value >>> 24) & 0xff));
        out.write((int) ((value >>> 16) & 0xff));
        out.write((int) ((value >>> 8) & 0xff));
        out.write((int) (value & 0xff));
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) length += part.length;
        byte[] result = new byte[length];
        int pos = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, pos, part.length);
            pos += part.length;
        }
        return result;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] asciiRaw(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] u16(int value) {
        return new byte[]{(byte) ((value >>> 8) & 0xff), (byte) (value & 0xff)};
    }

    private static byte[] u32(long value) {
        return new byte[]{(byte) ((value >>> 24) & 0xff), (byte) ((value >>> 16) & 0xff),
                (byte) ((value >>> 8) & 0xff), (byte) (value & 0xff)};
    }

    private static byte[] u64(long value) {
        return new byte[]{(byte) ((value >>> 56) & 0xff), (byte) ((value >>> 48) & 0xff),
                (byte) ((value >>> 40) & 0xff), (byte) ((value >>> 32) & 0xff),
                (byte) ((value >>> 24) & 0xff), (byte) ((value >>> 16) & 0xff),
                (byte) ((value >>> 8) & 0xff), (byte) (value & 0xff)};
    }

    private static byte[] i32(int value) {
        return u32(value & 0xffffffffL);
    }

    private static long readU32(byte[] data, int offset) {
        if (offset < 0 || offset + 4 > data.length) throw new IllegalArgumentException("读取越界");
        return ((long) (data[offset] & 0xff) << 24) | ((long) (data[offset + 1] & 0xff) << 16)
                | ((long) (data[offset + 2] & 0xff) << 8) | (data[offset + 3] & 0xffL);
    }

    private static long readU64(byte[] data, int offset) {
        if (offset < 0 || offset + 8 > data.length) throw new IllegalArgumentException("读取越界");
        return (readU32(data, offset) << 32) | readU32(data, offset + 4);
    }

    private static void putU32(byte[] data, int offset, long value) {
        data[offset] = (byte) ((value >>> 24) & 0xff);
        data[offset + 1] = (byte) ((value >>> 16) & 0xff);
        data[offset + 2] = (byte) ((value >>> 8) & 0xff);
        data[offset + 3] = (byte) (value & 0xff);
    }

    private static void putU64(byte[] data, int offset, long value) {
        putU32(data, offset, value >>> 32);
        putU32(data, offset + 4, value);
    }

    private static boolean contains(byte[] data, int start, int end, byte[] needle) {
        outer:
        for (int i = start; i <= end - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) continue outer;
            }
            return true;
        }
        return false;
    }

    private static String isoDate(Date when) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US);
        return format.format(when);
    }
}
