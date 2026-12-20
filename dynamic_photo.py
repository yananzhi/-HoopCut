"""Live Photo (Apple JPEG + MOV pair) and Android Motion Photo 1.0 export.

Only the metadata/container writers are vendored here; audio/video encoding and clip merging
reuse the same FFmpeg pipeline as media.export() so exported dynamic photos keep the original
sound and the same 0.3 s fade between merged goals.

Attribution / licenses
- Live Photo JPEG (Apple MakerNote 0x0011) and MOV metadata writers are adapted from
  efella/LivePhoto (MIT, Copyright (c) 2026 efella), with standard EXIF completeness tags added
  and Chinese progress/error messages. https://github.com/efella/LivePhoto
- Motion Photo 1.0 XMP / JPEG APP1 writer is adapted from yangzhen-23/video-to-live-photo
  (Apache-2.0, Copyright 2026 杨振), which in turn follows Google's Motion Photo 1.0 format.
  https://github.com/yangzhen-23/video-to-live-photo
The full license texts are kept in licenses/ and copied by build.py.
"""
from __future__ import annotations

import datetime
import os
import struct
import subprocess
import tempfile
import uuid
import xml.etree.ElementTree as ET
from pathlib import Path

import media

APPLE_MAKERNOTE_SIZE = 1568
STILL_SAMPLE = struct.pack(">II", 9, 1) + b"\xff"
_XMP_HEADER = b"http://ns.adobe.com/xap/1.0/\x00"
_CAMERA_NS = "http://ns.google.com/photos/1.0/camera/"
_CONTAINER_NS = "http://ns.google.com/photos/1.0/container/"
_ITEM_NS = "http://ns.google.com/photos/1.0/container/item/"


# --------------------------------------------------------------------------- destination helpers

def live_pair_paths(dest):
    """Return the same-stem JPEG + MOV paths for a Live Photo; force .jpg/.mov suffixes."""
    out = Path(dest).resolve()
    if out.suffix.lower() in (".jpg", ".jpeg", ".mov"):
        out = out.with_suffix(".jpg")
    elif out.suffix.lower() != ".jpg":
        out = out.with_name(out.name + ".jpg")
    base = out.with_suffix("")
    return base.with_suffix(".jpg"), base.with_suffix(".mov")


def motion_photo_path(dest):
    """Return a Motion Photo filename ending in MP.jpg as required by the format guidance."""
    out = Path(dest).resolve()
    if out.suffix.lower() in (".jpg", ".jpeg"):
        stem = out.stem
        parent = out.parent
    else:
        stem = out.name
        parent = out.parent
    if not stem.upper().endswith("MP"):
        stem += "MP"
    return parent / (stem + ".jpg")


# --------------------------------------------------------------------------- Apple Live Photo

def _canonical_uuid(value):
    try:
        return str(uuid.UUID(str(value))).upper()
    except (ValueError, AttributeError) as exc:
        raise ValueError("Live Photo 资产标识必须是标准 UUID") from exc


def _ascii(value):
    raw = value.encode("ascii") + b"\0"
    return raw, len(raw)


def _ifd(entries, ifd_offset):
    """Build a big-endian TIFF IFD; entries are (tag, type, count, raw_value_bytes)."""
    entries = sorted(entries, key=lambda e: e[0])
    data_start = ifd_offset + 2 + 12 * len(entries) + 4
    head = struct.pack(">H", len(entries))
    data = b""
    for tag, typ, count, raw in entries:
        if len(raw) <= 4:
            head += struct.pack(">HHI", tag, typ, count) + raw.ljust(4, b"\0")
        else:
            if (data_start + len(data)) % 2:
                data += b"\0"
            head += struct.pack(">HHII", tag, typ, count, data_start + len(data))
            data += raw
    head += struct.pack(">I", 0)
    return head + data


def build_apple_makernote(content_id):
    """Apple MakerNote with tag 0x0011 ContentIdentifier, padded like an iPhone's 1568 bytes."""
    identifier, cid_len = _ascii(_canonical_uuid(content_id))
    header = b"Apple iOS\0" + b"\x00\x01" + b"MM"
    entries = [
        (0x0001, 9, 1, struct.pack(">i", 11)),  # MakerNoteVersion
        (0x0011, 2, cid_len, identifier),       # ContentIdentifier
    ]
    return (header + _ifd(entries, len(header))).ljust(APPLE_MAKERNOTE_SIZE, b"\0")


def build_exif(content_id, when, width, height):
    """Big-endian EXIF APP1 payload with Apple MakerNote inside ExifIFD."""
    makernote = build_apple_makernote(content_id)
    dt, dt_len = _ascii(when.strftime("%Y:%m:%d %H:%M:%S"))
    make, make_len = _ascii("Apple")
    soft, soft_len = _ascii("HoopCut")
    width = int(width)
    height = int(height)
    if width <= 0 or height <= 0:
        raise ValueError("JPEG 尺寸无效")

    ifd0_offset = 8
    probe_entries = [
        (0x010F, 2, make_len, make), (0x0131, 2, soft_len, soft),
        (0x0213, 3, 1, struct.pack(">H", 1)), (0x8769, 4, 1, b"\0\0\0\0"),
    ]
    exif_offset = ifd0_offset + len(_ifd(probe_entries, ifd0_offset))
    exif_offset += exif_offset % 2
    ifd0 = _ifd([
        (0x010F, 2, make_len, make), (0x0131, 2, soft_len, soft),
        (0x0213, 3, 1, struct.pack(">H", 1)),
        (0x8769, 4, 1, struct.pack(">I", exif_offset)),
    ], ifd0_offset).ljust(exif_offset - ifd0_offset, b"\0")
    exif_ifd = _ifd([
        (0x9000, 7, 4, b"0232"),
        (0x9003, 2, dt_len, dt),
        (0x9004, 2, dt_len, dt),
        (0x9101, 7, 4, b"\x01\x02\x03\x00"),
        (0xA001, 3, 1, struct.pack(">H", 1)),
        (0xA002, 4, 1, struct.pack(">I", width)),
        (0xA003, 4, 1, struct.pack(">I", height)),
        (0x927C, 7, len(makernote), makernote),
    ], exif_offset)
    return b"Exif\0\0" + b"MM\x00\x2a" + struct.pack(">I", ifd0_offset) + ifd0 + exif_ifd


def _jpeg_size(jpeg):
    if jpeg[:2] != b"\xff\xd8":
        raise RuntimeError("不是有效的 JPEG 图片")
    pos = 2
    while pos + 4 <= len(jpeg):
        if jpeg[pos] != 0xFF:
            raise RuntimeError("JPEG 分段结构无效")
        while pos < len(jpeg) and jpeg[pos] == 0xFF:
            pos += 1
        if pos >= len(jpeg):
            break
        marker = jpeg[pos]
        pos += 1
        if marker in (0xD8, 0xD9) or 0xD0 <= marker <= 0xD7:
            continue
        if pos + 2 > len(jpeg):
            break
        length = struct.unpack_from(">H", jpeg, pos)[0]
        if length < 2:
            raise RuntimeError("JPEG 分段长度无效")
        if marker in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
            if pos + 7 > len(jpeg):
                break
            height, width = struct.unpack_from(">HH", jpeg, pos + 3)
            if width > 0 and height > 0:
                return width, height
        if marker == 0xDA:
            break
        pos += length
    raise RuntimeError("无法读取封面 JPEG 的尺寸")


def insert_exif(jpeg, exif_payload):
    """Replace leading APP0/APP1 segments with our EXIF APP1 block (keeps image data intact)."""
    if jpeg[:2] != b"\xff\xd8":
        raise RuntimeError("封面不是有效的 JPEG 图片")
    pos = 2
    while jpeg[pos] == 0xFF and jpeg[pos + 1] in (0xE0, 0xE1):
        pos += 2 + struct.unpack_from(">H", jpeg, pos + 2)[0]
    if len(exif_payload) + 2 > 0xFFFF:
        raise RuntimeError("EXIF 数据过大")
    app1 = b"\xff\xe1" + struct.pack(">H", len(exif_payload) + 2) + exif_payload
    return b"\xff\xd8" + app1 + jpeg[pos:]


def _box(typ, payload):
    return struct.pack(">I", 8 + len(payload)) + typ + payload


def _full(typ, version, flags, payload):
    return _box(typ, struct.pack(">I", (version << 24) | flags) + payload)


def _read_boxes(data, start, end):
    pos = start
    while pos + 8 <= end:
        size, typ = struct.unpack_from(">I4s", data, pos)
        hdr = 8
        if size == 1:
            size = struct.unpack_from(">Q", data, pos + 8)[0]
            hdr = 16
        elif size == 0:
            size = end - pos
        if size < hdr or pos + size > end:
            raise RuntimeError(f"视频容器 box 损坏: {typ!r} @ {pos}")
        yield typ, pos, pos + hdr, pos + size
        pos += size


def _top_level_boxes(f, file_size):
    boxes, pos = [], 0
    while pos + 8 <= file_size:
        f.seek(pos)
        size, typ = struct.unpack(">I4s", f.read(8))
        if size == 1:
            size = struct.unpack(">Q", f.read(8))[0]
        elif size == 0:
            size = file_size - pos
        if size < 8 or pos + size > file_size:
            raise RuntimeError("生成的 MOV 容器结构异常")
        boxes.append((typ, pos, size))
        pos += size
    return boxes


def _still_image_time_track(track_id, video_track_id, movie_ts, still_time, chunk_offset):
    """Timed metadata track carrying com.apple.quicktime.still-image-time (int8 -1)."""
    media_ts, sample_dur = 600, 1
    still_mts = max(0, int(round(still_time * movie_ts)))
    sample_mts = max(1, int(round(sample_dur / media_ts * movie_ts)))
    matrix = struct.pack(">9I", 0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)

    tkhd = _full(b"tkhd", 0, 0xF, struct.pack(">IIIII", 0, 0, track_id, 0, still_mts + sample_mts)
                 + b"\0" * 8 + struct.pack(">hhhH", 0, 0, 0, 0) + matrix + struct.pack(">II", 0, 0))
    tref = _box(b"tref", _box(b"cdsc", struct.pack(">I", video_track_id)))
    edits = []
    if still_mts > 0:
        edits.append(struct.pack(">Iii", still_mts, -1, 0x10000))
    edits.append(struct.pack(">Iii", sample_mts, 0, 0x10000))
    edts = _box(b"edts", _full(b"elst", 0, 0, struct.pack(">I", len(edits)) + b"".join(edits)))
    mdhd = _full(b"mdhd", 0, 0, struct.pack(">IIIIHH", 0, 0, media_ts, sample_dur, 0x55C4, 0))
    hdlr = _full(b"hdlr", 0, 0, b"mhlr" + b"meta" + b"\0" * 12 + b"\0")
    gmhd = _box(b"gmhd", _full(b"gmin", 0, 0, struct.pack(">HHHHhH", 0x40, 0x8000, 0x8000, 0x8000, 0, 0)))
    dinf = _box(b"dinf", _full(b"dref", 0, 0, struct.pack(">I", 1) + _full(b"alis", 0, 1, b"")))
    key_name = b"com.apple.quicktime.still-image-time"
    key_entry = _box(struct.pack(">I", 1),
                     _box(b"keyd", b"mdta" + key_name)
                     + _box(b"dtyp", struct.pack(">II", 0, 65)))
    mebx = _box(b"mebx", b"\0" * 6 + struct.pack(">H", 1) + _box(b"keys", key_entry))
    stbl = _box(b"stbl",
                _full(b"stsd", 0, 0, struct.pack(">I", 1) + mebx)
                + _full(b"stts", 0, 0, struct.pack(">III", 1, 1, sample_dur))
                + _full(b"stsc", 0, 0, struct.pack(">IIII", 1, 1, 1, 1))
                + _full(b"stsz", 0, 0, struct.pack(">III", 0, 1, len(STILL_SAMPLE)))
                + (_full(b"stco", 0, 0, struct.pack(">II", 1, chunk_offset))
                   if chunk_offset < 2 ** 32 else
                   _full(b"co64", 0, 0, struct.pack(">IQ", 1, chunk_offset))))
    mdia = _box(b"mdia", mdhd + hdlr + _box(b"minf", gmhd + dinf + stbl))
    return _box(b"trak", tkhd + edts + tref + mdia)


def _take_mdta_meta(moov, start, end):
    keep, meta = [], None
    for typ, bs, ps, be in _read_boxes(moov, start, end):
        if typ == b"meta" and meta is None:
            inner_start = ps + 4 if moov[ps + 4:ps + 8] != b"hdlr" else ps
            inner = moov[inner_start:be]
            if b"mdta" in inner[:40]:
                meta = _box(b"meta", inner)
                continue
        keep.append(moov[bs:be])
    return (_box(b"udta", b"".join(keep)) if keep else b""), meta


def add_still_image_time(mov_in, mov_out, still_time):
    """Add QuickTime mdta meta (content.identifier) and the still-image-time timed track."""
    size = os.path.getsize(mov_in)
    with open(mov_in, "rb") as f:
        boxes = _top_level_boxes(f, size)
        types = [b[0] for b in boxes]
        if b"moov" not in types:
            raise RuntimeError("生成的 MOV 缺少 moov")
        mi = types.index(b"moov")
        if any(t == b"mdat" for t in types[mi + 1:]):
            raise RuntimeError("MOV 容器布局不符合预期（moov 后仍有 mdat）")
        _, moov_pos, moov_size = boxes[mi]
        f.seek(moov_pos)
        moov = f.read(moov_size)

    hdr = 16 if struct.unpack_from(">I", moov, 0)[0] == 1 else 8
    children = list(_read_boxes(moov, hdr, len(moov)))
    mvhd = next(c for c in children if c[0] == b"mvhd")
    mv = moov[mvhd[2]:mvhd[3]]
    version = mv[0]
    if version == 1:
        movie_ts = struct.unpack_from(">I", mv, 20)[0]
        movie_dur = struct.unpack_from(">Q", mv, 24)[0]
        next_id_off = mvhd[2] + 4 + 8 + 8 + 4 + 8 + 4 + 2 + 10 + 36 + 24
    else:
        movie_ts = struct.unpack_from(">I", mv, 12)[0]
        movie_dur = struct.unpack_from(">I", mv, 16)[0]
        next_id_off = mvhd[2] + 4 + 4 + 4 + 4 + 4 + 4 + 2 + 10 + 36 + 24
    next_id = struct.unpack_from(">I", moov, next_id_off)[0]

    max_id, video_id = 0, None
    for c in children:
        if c[0] == b"trak":
            tid = None
            for t, _, ps, pe in _read_boxes(moov, c[2], c[3]):
                if t == b"tkhd":
                    v = moov[ps]
                    tid = struct.unpack_from(">I", moov, ps + (20 if v == 1 else 12))[0]
                    max_id = max(max_id, tid)
                elif t == b"mdia":
                    for mt, _, mps, mpe in _read_boxes(moov, ps, pe):
                        if mt == b"hdlr" and moov[mps + 8:mps + 12] == b"vide" and video_id is None:
                            video_id = tid
    if video_id is None:
        raise RuntimeError("生成的 MOV 缺少视频轨")
    track_id = max(next_id, max_id + 1)
    movie_seconds = movie_dur / movie_ts if movie_ts else still_time
    still_time = max(0.0, min(still_time, max(0.0, movie_seconds - 0.05)))

    extra_mdat = _box(b"mdat", STILL_SAMPLE)
    sample_offset = moov_pos + 8
    trak = _still_image_time_track(track_id, video_id, movie_ts, still_time, sample_offset)
    parts, mdta_meta = [], None
    for typ, bs, ps, be in children:
        raw = moov[bs:be]
        if typ == b"mvhd":
            raw = bytearray(raw)
            rel = next_id_off - bs
            raw[rel:rel + 4] = struct.pack(">I", track_id + 1)
            raw = bytes(raw)
        elif typ == b"trak":
            raw = bytearray(raw)
            for t, tbs, _, _ in _read_boxes(moov, ps, be):
                if t == b"tkhd":
                    raw[tbs - bs + 11] |= 0x0F
            raw = bytes(raw)
        elif typ == b"udta":
            raw, mdta_meta = _take_mdta_meta(moov, ps, be)
        if raw:
            parts.append(raw)
    if mdta_meta is None:
        raise RuntimeError("写入 Live Photo 视频元数据失败")
    new_moov = _box(b"moov", b"".join(parts) + mdta_meta + trak)

    with open(mov_in, "rb") as src, open(mov_out, "wb") as dst:
        remaining = moov_pos
        while remaining:
            chunk = src.read(min(remaining, 8 << 20))
            dst.write(chunk)
            remaining -= len(chunk)
        dst.write(extra_mdat)
        dst.write(new_moov)


# --------------------------------------------------------------------------- Android Motion Photo 1.0

def build_motion_xmp(video_size, presentation_us):
    if video_size <= 0:
        raise ValueError("Motion Photo 视频不能为空")
    if presentation_us < -1:
        raise ValueError("Motion Photo 时间戳无效")
    xml = f'''<x:xmpmeta xmlns:x="adobe:ns:meta/">
  <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
    <rdf:Description
      xmlns:Camera="{_CAMERA_NS}"
      xmlns:GContainer="{_CONTAINER_NS}"
      xmlns:GContainerItem="{_ITEM_NS}"
      Camera:MotionPhoto="1"
      Camera:MotionPhotoVersion="1"
      Camera:MotionPhotoPresentationTimestampUs="{presentation_us}"
      Camera:MicroVideo="1"
      Camera:MicroVideoVersion="1"
      Camera:MicroVideoOffset="{video_size}"
      Camera:MicroVideoPresentationTimestampUs="{presentation_us}">
      <GContainer:Directory>
        <rdf:Seq>
          <rdf:li rdf:parseType="Resource">
            <GContainer:Item GContainerItem:Mime="image/jpeg" GContainerItem:Semantic="Primary" GContainerItem:Length="0" GContainerItem:Padding="0" />
          </rdf:li>
          <rdf:li rdf:parseType="Resource">
            <GContainer:Item GContainerItem:Mime="video/mp4" GContainerItem:Semantic="MotionPhoto" GContainerItem:Length="{video_size}" GContainerItem:Padding="0" />
          </rdf:li>
        </rdf:Seq>
      </GContainer:Directory>
    </rdf:Description>
  </rdf:RDF>
</x:xmpmeta>'''
    return xml.encode("utf-8")


def _jpeg_segments(jpeg):
    if not jpeg.startswith(b"\xff\xd8"):
        raise ValueError("输入不是有效的 JPEG 文件")
    pos = 2
    while pos + 1 < len(jpeg):
        if jpeg[pos] != 0xFF:
            raise ValueError("JPEG 标记结构无效")
        while pos < len(jpeg) and jpeg[pos] == 0xFF:
            pos += 1
        if pos >= len(jpeg):
            break
        marker = jpeg[pos]
        start = pos - 1
        if marker in (0xD9, 0xDA):
            break
        if marker == 0x00 or 0xD0 <= marker <= 0xD8:
            pos += 1
            continue
        if pos + 2 >= len(jpeg):
            raise ValueError("JPEG 分段长度缺失")
        length = int.from_bytes(jpeg[pos + 1:pos + 3], "big")
        if length < 2:
            raise ValueError("JPEG 分段长度无效")
        end = pos + 1 + length
        if end > len(jpeg):
            raise ValueError("JPEG 分段超出文件边界")
        yield marker, start, end, pos + 3
        pos = end


def extract_standard_xmp(jpeg):
    for marker, _start, end, payload_start in _jpeg_segments(jpeg):
        payload = jpeg[payload_start:end]
        if marker == 0xE1 and payload.startswith(_XMP_HEADER):
            return payload[len(_XMP_HEADER):]
    raise ValueError("JPEG 中没有标准 XMP 元数据")


def insert_xmp(jpeg, packet):
    """Insert or replace the standard XMP APP1 segment without re-encoding JPEG."""
    if not jpeg.startswith(b"\xff\xd8"):
        raise ValueError("输入不是有效的 JPEG 文件")
    payload = _XMP_HEADER + packet
    if len(payload) > 65_533:
        raise ValueError("XMP 数据过大，无法放入 JPEG APP1 分段")
    segment = b"\xff\xe1" + (len(payload) + 2).to_bytes(2, "big") + payload
    insertion = 2
    for marker, start, end, payload_start in _jpeg_segments(jpeg):
        old_payload = jpeg[payload_start:end]
        if marker == 0xE1 and old_payload.startswith(_XMP_HEADER):
            return jpeg[:start] + segment + jpeg[end:]
        if marker in (0xE0, 0xE1):
            insertion = end
    return jpeg[:insertion] + segment + jpeg[insertion:]


def inspect_motion_photo(path):
    data = Path(path).read_bytes()
    packet = extract_standard_xmp(data)
    root = ET.fromstring(packet)
    description = root.find(".//{http://www.w3.org/1999/02/22-rdf-syntax-ns#}Description")
    if description is None:
        raise ValueError("Motion Photo XMP 缺少描述节点")
    motion = int(description.attrib.get(f"{{{_CAMERA_NS}}}MotionPhoto", "0"))
    version = int(description.attrib.get(f"{{{_CAMERA_NS}}}MotionPhotoVersion", "0"))
    timestamp = int(description.attrib.get(f"{{{_CAMERA_NS}}}MotionPhotoPresentationTimestampUs", "-1"))
    video_length = 0
    for item in root.findall(f".//{{{_CONTAINER_NS}}}Item"):
        if item.attrib.get(f"{{{_ITEM_NS}}}Semantic") == "MotionPhoto":
            if item.attrib.get(f"{{{_ITEM_NS}}}Mime") != "video/mp4":
                raise ValueError("Motion Photo 视频 MIME 类型无效")
            video_length = int(item.attrib.get(f"{{{_ITEM_NS}}}Length", "0"))
            break
    if motion != 1 or version != 1 or video_length <= 0:
        raise ValueError("文件没有完整的 Motion Photo 1.0 元数据")
    if video_length > len(data):
        raise ValueError("Motion Photo 声明的视频长度超出文件边界")
    video_offset = len(data) - video_length
    if video_offset + 8 > len(data) or data[video_offset + 4:video_offset + 8] != b"ftyp":
        raise ValueError("Motion Photo 末尾不是有效的 MP4 视频")
    return dict(motion_photo=True, version=version, presentation_timestamp_us=timestamp,
                video_length=video_length, video_offset=video_offset)


# --------------------------------------------------------------------------- shared pipeline

def _extract_jpeg(video, at):
    cmd = [media._tool("ffmpeg"), "-hide_banner", "-nostdin", "-y", "-v", "error",
           "-ss", f"{at:.6f}", "-i", str(video), "-frames:v", "1", "-q:v", "1",
           "-f", "image2pipe", "-vcodec", "mjpeg", "-"]
    result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL,
                            creationflags=media._FLAGS, timeout=60)
    if result.returncode or not result.stdout:
        detail = result.stderr.decode("utf-8", "replace")[-300:]
        raise RuntimeError("封面帧提取失败。" + detail)
    return result.stdout


def _encode_mp4(root, source, clips, has_audio, progress, start=0.0, stop=0.75):
    """Encode/merge the selected ranges to one H.264 + AAC MP4 (same fades as video export)."""
    total = sum(b - a for a, b in clips)
    done = 0.0
    manifest = []
    final = None
    for index, (a, b) in enumerate(clips, 1):
        clip = root / f"clip{index}.mp4"
        sec = b - a
        extra_vf, af = media._fades(index - 1, len(clips), sec, has_audio)
        flags = ["-movflags", "+faststart"] if len(clips) == 1 else []
        span = stop - start
        media._encode([*media._INPUT, "-ss", f"{a:.6f}", "-i", source, "-t", f"{sec:.6f}",
                       *media._transcode(extra_vf=extra_vf, af=af), *flags, str(clip)], sec,
                      f"正在生成第 {index} / {len(clips)} 段动态画面", progress,
                      start + span * done / total, start + span * (done + sec) / total)
        done += sec
        manifest.append(f"file {clip.name}\n")
        final = clip
    if len(clips) > 1:
        listing = root / "clips.txt"
        listing.write_text("".join(manifest), encoding="ascii")
        final = root / "dynamic.mp4"
        span = stop - start
        media._encode(["-protocol_whitelist", "file", "-f", "concat", "-safe", "1",
                       "-i", str(listing), "-c", "copy", "-movflags", "+faststart",
                       str(final)], total, "正在合并动态画面", progress,
                      start + span * 0.96, stop)
    return final, total


def _still_time(clips, movie_duration):
    """Pick a cover time that is never inside the fade-to-black between merged goals.

    For a single clip this is the middle of the encoded movie. For merged clips the middle of
    the final file can coincide with the fade boundary (a black frame), so use the middle of the
    first clip's timeline instead; Motion Photo timestamps and Live Photo still-image-time use
    this same value.
    """
    target = (clips[0][1] - clips[0][0]) / 2.0 if len(clips) > 1 else movie_duration / 2.0
    return max(0.0, min(target, max(0.0, movie_duration - 0.05)))


def _remux_live_mov(mp4, out_mov, content_id, when):
    fmt = when.strftime("%Y-%m-%dT%H:%M:%S%z")
    utc = when.astimezone(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%S.000000Z")
    cmd = [media._tool("ffmpeg"), "-hide_banner", "-nostdin", "-y", "-v", "error",
           "-i", str(mp4), "-map", "0:v:0", "-map", "0:a:0?", "-map_metadata", "-1",
           "-map_chapters", "-1", "-c:v", "copy", "-c:a", "copy", "-f", "mov",
           "-movflags", "use_metadata_tags",
           "-metadata", f"com.apple.quicktime.content.identifier={content_id}",
           "-metadata", f"com.apple.quicktime.creationdate={fmt}",
           "-metadata", f"creation_time={utc}", str(out_mov)]
    result = subprocess.run(cmd, capture_output=True, stdin=subprocess.DEVNULL,
                            creationflags=media._FLAGS, timeout=120)
    if result.returncode:
        detail = result.stderr.decode("utf-8", "replace")[-400:]
        raise RuntimeError("生成 Live Photo 视频失败。" + detail)


def _cover_time(cover_time, clips, movie_duration):
    if cover_time is None:
        return _still_time(clips, movie_duration)
    return max(0.0, min(float(cover_time), max(0.0, movie_duration - 0.05)))


def export_live_photo(path, dest, ranges, progress, audio=None, piece=None, cover_time=None):
    """Export a same-stem JPEG + MOV Live Photo pair (with sound when the source has audio)."""
    source = media._source(path)
    info = media.inspect_video(source)
    has_audio = info.get("audio") is not None
    clips = media._clips(ranges, info["duration"])
    jpg_out, mov_out = live_pair_paths(dest)
    if Path(path).resolve() in (jpg_out, mov_out):
        raise ValueError("导出路径不能覆盖原视频。")
    jpg_out.parent.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=jpg_out.parent) as work:
        root = Path(work)
        mp4, _total = _encode_mp4(root, source, clips, has_audio,
                                  progress, 0.0, 0.72)
        if audio is not None and piece is not None:
            import audio_engine
            audio_engine.apply_audio_to_mp4(mp4, audio, piece, has_audio)
        movie_duration = media.inspect_video(str(mp4))["duration"]
        still_time = _cover_time(cover_time, clips, movie_duration)
        content_id = str(uuid.uuid4()).upper()
        when = datetime.datetime.now().astimezone()

        progress(0.76, "正在写入 Live Photo 视频元数据")
        raw_mov = root / "raw.mov"
        live_mov = root / "live.mov"
        _remux_live_mov(mp4, raw_mov, content_id, when)
        add_still_image_time(raw_mov, live_mov, still_time)

        progress(0.88, "正在生成 Live Photo 封面")
        jpeg = _extract_jpeg(mp4, still_time)
        width, height = _jpeg_size(jpeg)
        (root / "live.jpg").write_bytes(insert_exif(jpeg, build_exif(content_id, when, width, height)))

        progress(0.97, "正在保存 Live Photo")
        os.replace(live_mov, mov_out)
        os.replace(root / "live.jpg", jpg_out)
    progress(1.0, "Live Photo 已导出")


def export_motion_photo(path, dest, ranges, progress, audio=None, piece=None, cover_time=None):
    """Export a single JPEG with an appended MP4 (Android Motion Photo 1.0, audio preserved)."""
    source = media._source(path)
    info = media.inspect_video(source)
    has_audio = info.get("audio") is not None
    clips = media._clips(ranges, info["duration"])
    out = media._output(path, motion_photo_path(dest))
    with tempfile.TemporaryDirectory(dir=out.parent) as work:
        root = Path(work)
        mp4, _total = _encode_mp4(root, source, clips, has_audio,
                                  progress, 0.0, 0.86)
        if audio is not None and piece is not None:
            import audio_engine
            audio_engine.apply_audio_to_mp4(mp4, audio, piece, has_audio)
        movie_duration = media.inspect_video(str(mp4))["duration"]
        still_time = _cover_time(cover_time, clips, movie_duration)
        progress(0.90, "正在提取 Motion Photo 封面")
        jpeg = _extract_jpeg(mp4, still_time)
        video = mp4.read_bytes()
        packet = build_motion_xmp(len(video), round(still_time * 1_000_000))
        target = root / "motion.jpg"
        target.write_bytes(insert_xmp(jpeg, packet) + video)
        inspect_motion_photo(target)
        progress(0.97, "正在保存 Motion Photo")
        os.replace(target, out)
    progress(1.0, "Motion Photo 已导出")
