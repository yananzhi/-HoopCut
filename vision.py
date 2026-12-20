"""Local basketball event detection with the bundled YOLOv8n model and two-stage scanning."""
from collections import deque
import math
from pathlib import Path
from time import monotonic

import cv2
import numpy as np
import onnxruntime as ort

ROOT = Path(__file__).resolve().parent
MODEL = ROOT / "models" / "yolov8n_ball_hoop.onnx"
INPUT_SIZE = 640
YOLO_NAMES = {0: "ball", 1: "hoop"}
# Sampling is defined in seconds, independent of video frame rate. The scan
# selects the frame closest to each target timestamp on a fixed time grid.
COARSE_STEP_SEC = {"fixed": .2, "auto": .2, "moving": 1 / 6}
REFINE_STEP_SEC = .08
# A shot may stay near the rim plane for several samples while the ball is
# detected around the ring; keep enough trajectory history to pair the clear
# above-rim point with the first below-rim point.
CROSSING_WINDOW_SEC = .8
PATH_RETAIN_SEC = .9
CROSSING_LIMIT = .38
LONG_PAIR_SEC = .43
LONG_PAIR_BX_LIMIT = .35
LONG_PAIR_PX_LIMIT = 1.0
LONG_PAIR_BY_MIN = .45
NET_GUARD_BX = .38
NET_GUARD_BY = .55
NO_NET_GUARD_CROSSING = .30


def _session(gpu):
    options = ort.SessionOptions()
    options.enable_mem_pattern = False
    options.intra_op_num_threads = 6
    options.execution_mode = ort.ExecutionMode.ORT_SEQUENTIAL
    options.log_severity_level = 3
    providers = ["CPUExecutionProvider"]
    if gpu and "DmlExecutionProvider" in ort.get_available_providers():
        providers.insert(0, "DmlExecutionProvider")
    return ort.InferenceSession(str(MODEL), sess_options=options, providers=providers)


def _yolo_input(image):
    """YOLOv8n letterbox preprocessing: RGB, 114 padding, NCHW float / 255."""
    height, width = image.shape[:2]
    scale = min(INPUT_SIZE / width, INPUT_SIZE / height)
    resized_width = round(width * scale)
    resized_height = round(height * scale)
    resized = cv2.resize(image, (resized_width, resized_height), interpolation=cv2.INTER_LINEAR)
    horizontal = INPUT_SIZE - resized_width
    vertical = INPUT_SIZE - resized_height
    left = round(horizontal / 2 - .1)
    right = round(horizontal / 2 + .1)
    top = round(vertical / 2 - .1)
    bottom = round(vertical / 2 + .1)
    boxed = cv2.copyMakeBorder(
        resized, top, bottom, left, right, cv2.BORDER_CONSTANT, value=(114, 114, 114)
    )
    rgb = boxed[:, :, ::-1]
    tensor = np.ascontiguousarray(rgb.transpose(2, 0, 1)[None], dtype=np.float32) / 255.0
    return tensor, scale, left, top


def _yolo_objects(output, image_width, image_height, offset_x=0, offset_y=0,
                  scale=1., pad_x=0, pad_y=0, confidence=.10, iou=.70):
    predictions = np.asarray(output)
    if predictions.ndim == 3:
        predictions = predictions[0]
    if predictions.ndim != 2:
        raise RuntimeError(f"YOLO ONNX 输出维度不受支持: {predictions.shape}")
    # Ultralytics 8.1.46 exports [1, 4 + classes, 8400].
    if predictions.shape[0] == 4 + len(YOLO_NAMES):
        predictions = predictions.T
    if predictions.shape[1] != 4 + len(YOLO_NAMES):
        raise RuntimeError(f"YOLO ONNX 输出类别数不匹配: {predictions.shape}")

    xywh = predictions[:, :4].astype(np.float32, copy=False)
    class_scores = predictions[:, 4:].astype(np.float32, copy=False)
    class_ids = class_scores.argmax(axis=1)
    scores = class_scores.max(axis=1)
    selected = []

    for class_id in (0, 1):
        threshold = confidence if class_id == 0 else max(.07, confidence * .8)
        indices = np.flatnonzero((class_ids == class_id) & (scores >= threshold))
        if not indices.size:
            continue
        centers = xywh[indices]
        corners = np.empty_like(centers)
        corners[:, 0] = centers[:, 0] - centers[:, 2] / 2
        corners[:, 1] = centers[:, 1] - centers[:, 3] / 2
        corners[:, 2] = centers[:, 0] + centers[:, 2] / 2
        corners[:, 3] = centers[:, 1] + centers[:, 3] / 2
        boxes_for_nms = [
            [float(x1), float(y1), float(max(0, x2 - x1)), float(max(0, y2 - y1))]
            for x1, y1, x2, y2 in corners
        ]
        keep = cv2.dnn.NMSBoxes(
            boxes_for_nms, scores[indices].astype(float).tolist(), threshold, iou
        )
        if keep is None or len(keep) == 0:
            continue
        keep = list(np.asarray(keep).reshape(-1))[:3]
        keep.sort(key=lambda index: -float(scores[indices[index]]))
        for local_index in keep:
            source_index = int(indices[int(local_index)])
            x1, y1, x2, y2 = map(float, corners[int(local_index)])
            # Undo letterboxing, then restore the full-frame crop origin.
            x1 = min(image_width, max(0., (x1 - pad_x) / scale))
            y1 = min(image_height, max(0., (y1 - pad_y) / scale))
            x2 = min(image_width, max(0., (x2 - pad_x) / scale))
            y2 = min(image_height, max(0., (y2 - pad_y) / scale))
            box_width = max(1., x2 - x1)
            box_height = max(1., y2 - y1)
            if box_width < 2 or box_height < 2:
                continue
            score = float(scores[source_index])
            if class_id == 0:
                selected.append(("ball", (
                    (x1 + x2) / 2 + offset_x,
                    (y1 + y2) / 2 + offset_y,
                    (box_width + box_height) / 2,
                    score,
                )))
            else:
                # The BHE checkpoint labels the whole hoop. Its rim plane lies
                # 28% of the box height above the box center.
                selected.append(("hoop", (
                    (x1 + x2) / 2 + offset_x,
                    y1 + .22 * box_height + offset_y,
                    box_width,
                    score,
                )))

    rims = [item for name, item in selected if name == "hoop"]
    balls = [item for name, item in selected if name == "ball"]
    rims.sort(key=lambda item: -item[3])
    balls.sort(key=lambda item: -item[3])
    return rims, balls


class Detector:
    """ONNX Runtime wrapper for the bundled YOLOv8n detector."""

    def __init__(self, gpu=True):
        if not MODEL.is_file():
            raise FileNotFoundError(f"未找到 YOLOv8n 模型: {MODEL}")
        try:
            self.session = _session(gpu)
        except Exception:
            if not gpu:
                raise
            self.session = _session(False)
        self.gpu = "DmlExecutionProvider" in self.session.get_providers()
        self.model = "yolov8n"
        self.input_name = self.session.get_inputs()[0].name
        self.output_names = [item.name for item in self.session.get_outputs()]

    @staticmethod
    def display_name():
        return "YOLOv8n"

    def infer(self, image, offset_x=0, offset_y=0):
        height, width = image.shape[:2]
        feed, scale, pad_x, pad_y = _yolo_input(image)
        try:
            outputs = self.session.run(self.output_names, {self.input_name: feed})
        except Exception:
            if not self.gpu:
                raise
            self.session = _session(False)
            self.gpu = False
            self.input_name = self.session.get_inputs()[0].name
            self.output_names = [item.name for item in self.session.get_outputs()]
            outputs = self.session.run(self.output_names, {self.input_name: feed})
        return _yolo_objects(
            outputs[0], width, height, offset_x, offset_y,
            scale=scale, pad_x=pad_x, pad_y=pad_y,
        )


class TimeGridSampler:
    """Select the frame closest to each target on a fixed absolute time grid.

    Targets are ``start + k * step`` in seconds. Frame rate only determines which
    frame is nearest each target; it never changes the sampling cadence.
    """

    def __init__(self, start, end, step, half_frame):
        self.end = float(end)
        self.step = float(step)
        self.half_frame = float(half_frame)
        self.next_target = float(start)

    @property
    def active(self):
        return self.next_target <= self.end + 1e-9

    def accept(self, time_s):
        if not self.active or time_s + self.half_frame < self.next_target:
            return False
        self.next_target += self.step
        while (self.next_target <= self.end + 1e-9
               and self.next_target + self.half_frame <= time_s):
            self.next_target += self.step
        return True


class Tracker:
    """Associate ball tracks with hoops and collect candidate windows."""

    def __init__(self, mode, sample_period=.1, collect_seeds=True):
        self.ttl = max(
            {"fixed": 2.5, "moving": .26, "auto": .55}[mode],
            sample_period * 1.7,
        )
        self.rims = []
        self.events = []
        self.seeds = []
        self.rim_observations = []
        self.collect_seeds = collect_seeds
        self.crossing_limit = CROSSING_LIMIT
        self.pair_window = CROSSING_WINDOW_SEC
        self.path_retain = PATH_RETAIN_SEC
        self._next_rim_id = 0

    def step(self, time_s, rims, balls):
        self.rims = [rim for rim in self.rims if time_s - rim["seen"] <= self.ttl]
        # Process stronger rim detections first so duplicate boxes on one hoop
        # collapse into a single track instead of multiplying candidate seeds.
        for x, y, width, score in sorted(rims, key=lambda item: -item[3]):
            if width <= 0:
                continue
            nearby = [
                rim for rim in self.rims
                if .5 < width / rim["w"] < 2
                and math.hypot(x - rim["x"], y - rim["y"]) < 1.6 * width
            ]
            if nearby:
                rim = min(nearby, key=lambda item: math.hypot(x - item["x"], y - item["y"]))
                if rim["seen"] == time_s:
                    # Second box on the same hoop in the same frame.
                    continue
            else:
                rim = {"id": self._next_rim_id, "path": deque(), "count": 0}
                self._next_rim_id += 1
                self.rims.append(rim)
            rim.update(x=x, y=y, w=width, seen=time_s, count=rim["count"] + 1)
            rim["score"] = max(float(score), float(rim.get("score", 0.0)))
            self.rim_observations.append({
                "time": time_s, "x": x, "y": y, "width": width, "score": score
            })
        # Collapse stale duplicate tracks that describe the same physical hoop.
        if len(self.rims) > 1:
            ordered = sorted(self.rims, key=lambda item: (item["seen"], item["count"]), reverse=True)
            kept = []
            for rim in ordered:
                if any(.5 < rim["w"] / other["w"] < 2
                       and math.hypot(rim["x"] - other["x"], rim["y"] - other["y"])
                       < 1.2 * max(rim["w"], other["w"])
                       for other in kept):
                    continue
                kept.append(rim)
            self.rims = kept

        for rim in self.rims:
            x, y, width = rim["x"], rim["y"], rim["w"]
            path = rim["path"]
            while path and time_s - path[0][0] > self.path_retain:
                path.popleft()
            close = [
                (time_s, (bx - x) / width, (by - y) / width, score)
                for bx, by, diameter, score in balls
                if .12 * width < diameter < 1.25 * width
                and abs(bx - x) < 2.8 * width
                and -3.5 * width < by - y < 2.2 * width
            ]
            if self.collect_seeds and rim["count"] >= 2 and rim.get("score", 0.0) >= .15:
                # Coarse proposals: reject transient low-score hoops and look
                # slightly farther above a persistent tracked hoop so a ball
                # approaching it still opens a refine window.
                for ball_x, ball_y, diameter, ball_score in balls:
                    if not (.12 * width < diameter < 1.25 * width
                            and abs(ball_x - x) < 2.8 * width
                            and -4.8 * width < ball_y - y < 2.2 * width):
                        continue
                    bx = (ball_x - x) / width
                    by = (ball_y - y) / width
                    if abs(bx) < 2.8 and -4.5 < by < 1.8 and ball_score >= .08:
                        seed = {
                            "time": time_s,
                            "rim": {"x": x, "y": y, "width": width},
                        }
                        if not self.seeds or (
                            self.seeds[-1]["time"] != time_s
                            or math.hypot(self.seeds[-1]["rim"]["x"] - x,
                                          self.seeds[-1]["rim"]["y"] - y) > width
                        ):
                            self.seeds.append(seed)
            if rim["count"] >= 2:
                for _, bx, by, ball_score in close:
                    # Keep the current-frame lateral envelope; finer fixed-time
                    # sampling gives a frame closer to the hoop center.
                    if not (.13 < by < 1.65 and abs(bx) < .53 and ball_score >= .13):
                        continue
                    for previous_time, px, py, previous_score in reversed(path):
                        dt = time_s - previous_time
                        if (py > -.07 or by - py < .38 or previous_score < .14
                                or dt < 0 or dt > self.pair_window):
                            continue
                        # The longer pairing window is only for a clear, fairly
                        # central above/below pair. This lets a shot that hovered
                        # near the rim plane for a few samples still score without
                        # admitting stale or far-away ball tracks.
                        if dt > LONG_PAIR_SEC and (
                            abs(bx) > LONG_PAIR_BX_LIMIT
                            or abs(px) > LONG_PAIR_PX_LIMIT
                            or by < LONG_PAIR_BY_MIN
                        ):
                            continue
                        fraction = -py / (by - py)
                        crossing = px + (bx - px) * fraction
                        if abs(crossing) > self.crossing_limit or abs(px - bx) > 2.3:
                            continue
                        if abs(bx) > NET_GUARD_BX and by < NET_GUARD_BY and abs(crossing) > NO_NET_GUARD_CROSSING:
                            continue
                        score = .54 + .18 * ball_score + .10 * previous_score + .08 * (1 - abs(crossing) * 2)
                        event_time = previous_time + fraction * (time_s - previous_time)
                        self.add(event_time, score, (x, y, width))
                        break
            path.extend(close)

    def add(self, time_s, score, rim=None):
        event = {"time": round(time_s, 3), "confidence": round(min(.98, score), 3)}
        if rim is not None:
            event["rim"] = {"x": float(rim[0]), "y": float(rim[1]), "width": float(rim[2]),
                            "time": event["time"]}
        if self.events and time_s - self.events[-1]["time"] < 1.38:
            if score <= self.events[-1]["confidence"]:
                return
            self.events.pop()
        self.events.append(event)


def _compatible_rim(left, right):
    if not left or not right:
        return True
    lw, rw = max(1., float(left["width"])), max(1., float(right["width"]))
    ratio = lw / rw
    if not .5 <= ratio <= 2.:
        return False
    return math.hypot(float(left["x"]) - float(right["x"]),
                      float(left["y"]) - float(right["y"])) <= max(lw, rw) * 5.


def _merge_candidate_windows(coarse, duration, seconds=2.5, mode="auto"):
    entries = []
    observations = coarse.rim_observations
    for seed in coarse.seeds:
        rim = seed["rim"]
        entries.append({
            "start": max(0., seed["time"] - seconds),
            "end": min(duration, seed["time"] + seconds),
            "hint": dict(rim, time=seed["time"]),
        })
    for event in coarse.events:
        if any(abs(seed["time"] - event["time"]) < 1.2 for seed in coarse.seeds):
            continue
        event_rim = event.get("rim")
        if event_rim:
            hint = dict(event_rim)
        else:
            nearest = min(observations, key=lambda item: abs(item["time"] - event["time"])) if observations else None
            hint = dict(nearest) if nearest else None
            if hint is not None:
                hint["time"] = event["time"]
        entries.append({
            "start": max(0., event["time"] - seconds),
            "end": min(duration, event["time"] + seconds),
            "hint": hint,
        })
    entries.sort(key=lambda item: (item["start"], item["end"]))

    windows = []
    for entry in entries:
        matching = []
        for index, window in enumerate(windows):
            if window["end"] < entry["start"]:
                continue
            if mode == "moving" or _compatible_rim(window["hint"], entry["hint"]):
                matching.append(index)
        if not matching:
            windows.append({
                "start": entry["start"],
                "end": entry["end"],
                "hint": entry["hint"],
                "hints": [entry["hint"]] if entry["hint"] else [],
            })
            continue
        # Merge with every overlapping compatible window, not only the last
        # one, so alternating hoops or interleaved seeds cannot duplicate scans.
        first = matching[0]
        base = windows[first]
        base["start"] = min(base["start"], entry["start"])
        base["end"] = max(base["end"], entry["end"])
        if base["hint"] is None:
            base["hint"] = entry["hint"]
        if entry["hint"]:
            base["hints"].append(entry["hint"])
        for index in reversed(matching[1:]):
            other = windows.pop(index)
            base["start"] = min(base["start"], other["start"])
            base["end"] = max(base["end"], other["end"])
            if base["hint"] is None:
                base["hint"] = other["hint"]
            base["hints"].extend(other["hints"])
    windows.sort(key=lambda item: item["start"])
    return windows


def _hint_at(window, time_s, mode):
    hints = window.get("hints", [])
    nearby = [item for item in hints if abs(float(item["time"]) - time_s) <= .75]
    if nearby:
        return min(nearby, key=lambda item: abs(float(item["time"]) - time_s))
    return window.get("hint") if mode == "fixed" else None


def _fixed_crop(image, hint):
    if not hint:
        return image, 0, 0
    height, width = image.shape[:2]
    side = min(min(height, width), max(320, int(float(hint["width"]) * 12)))
    if side >= min(height, width):
        # Keep a square local court view even when the source is portrait.
        side = min(height, width)
    side = max(1, side)
    center_x, center_y = int(hint["x"]), int(hint["y"])
    left = max(0, min(width - side, center_x - side // 2))
    top = max(0, min(height - side, center_y - side // 2))
    return image[top:top + side, left:left + side], left, top


def _choose_rim(rims, reference):
    if not rims:
        return None
    if reference:
        ref_x, ref_y = float(reference["x"]), float(reference["y"])
        ref_w = max(1., float(reference["width"]))
        nearby = [
            rim for rim in rims
            if .4 < rim[2] / ref_w < 2.5
            and math.hypot(rim[0] - ref_x, rim[1] - ref_y) < max(2.5 * ref_w, 140.)
        ]
        if nearby:
            return min(nearby, key=lambda rim: math.hypot(rim[0] - ref_x, rim[1] - ref_y))
        # If the camera panned far, still prefer the strongest global detection.
    return max(rims, key=lambda rim: rim[3])


def _update_local_hint(previous, rims, time_s, reference):
    rim = _choose_rim(rims, reference or previous)
    if rim is None:
        return previous
    x, y, width, _ = rim
    if previous is None:
        return {"x": float(x), "y": float(y), "width": float(width), "time": time_s}
    return {
        "x": float(.55 * previous["x"] + .45 * x),
        "y": float(.55 * previous["y"] + .45 * y),
        "width": float(.55 * previous["width"] + .45 * width),
        "time": time_s,
    }


def _crop_hint(window, time_s, mode, local_hint):
    if mode == "fixed":
        return _hint_at(window, time_s, mode)
    if local_hint and time_s - local_hint["time"] <= (1.0 if mode == "moving" else 1.25):
        return local_hint
    return _hint_at(window, time_s, mode)


def _deduplicate(events, tolerance=1.38):
    result = []
    for event in sorted(events, key=lambda item: item["time"]):
        if result and event["time"] - result[-1]["time"] < tolerance:
            if event["confidence"] > result[-1]["confidence"]:
                result[-1] = event
            continue
        result.append(event)
    return result


def _refine_windows(path, fps, windows, detector, mode, progress):
    sample_period = REFINE_STEP_SEC
    refined = Tracker(mode, sample_period=sample_period, collect_seeds=False)
    half_frame = .5 / max(1., fps)
    total = max(.1, sum((window["end"] - window["start"]) / sample_period for window in windows))
    completed = 0.
    for index, window in enumerate(windows, 1):
        cap = cv2.VideoCapture(str(path))
        if not cap.isOpened():
            raise RuntimeError("视频精扫无法重新打开")
        cap.set(cv2.CAP_PROP_POS_MSEC, window["start"] * 1000)
        # Fixed absolute time grid: targets are start + k * sample_period,
        # independent of the video frame rate. Select the frame closest to
        # each target timestamp.
        sampler = TimeGridSampler(window["start"], window["end"], sample_period, half_frame)
        last_time = -1.
        local_hint = None
        try:
            while sampler.active:
                if not cap.grab():
                    break
                time_s = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000
                if not math.isfinite(time_s):
                    time_s = last_time + 1 / max(1., fps) if last_time >= 0 else window["start"]
                elif time_s > window["end"] + half_frame:
                    break
                if not sampler.accept(time_s):
                    continue
                ok, image = cap.retrieve()
                if not ok:
                    continue
                if time_s <= last_time:
                    time_s = last_time + 1 / max(1., fps)
                last_time = time_s
                hint = _crop_hint(window, time_s, mode, local_hint)
                if hint:
                    crop, offset_x, offset_y = _fixed_crop(image, hint)
                else:
                    crop, offset_x, offset_y = image, 0, 0
                detections = detector.infer(crop, offset_x, offset_y)
                if hint and not detections[0]:
                    # Stale crop after a camera pan (or a missed hoop box):
                    # fall back to the whole frame for this sample.
                    detections = detector.infer(image)
                if mode != "fixed":
                    local_hint = _update_local_hint(
                        local_hint, detections[0], time_s, hint or local_hint
                    )
                refined.step(time_s, *detections)
                completed += sample_period
                progress(
                    .44 + .54 * min(1., completed / total),
                    f"精扫第 {index} / {len(windows)} 段 · 已找到 {len(refined.events)} 个候选",
                )
        finally:
            cap.release()
    return refined.events


def _strip_internal(events):
    result = []
    for event in events:
        item = dict(event)
        item.pop("rim", None)
        result.append(item)
    return result


def detect(path, mode, progress, detector="yolov8n"):
    if detector != "yolov8n":
        raise ValueError("当前版本仅内置 YOLOv8n 模型。")
    progress(0., f"正在加载本地{Detector.display_name()}模型")
    inference = Detector(gpu=True)
    progress(.01, f"{Detector.display_name()} 已加载 · {'GPU' if inference.gpu else 'CPU'}")
    cap = cv2.VideoCapture(str(path))
    coarse = None
    try:
        fps = cap.get(cv2.CAP_PROP_FPS)
        frame_count = cap.get(cv2.CAP_PROP_FRAME_COUNT)
        if not cap.isOpened() or not math.isfinite(fps) or not 0 < fps < 1000:
            raise RuntimeError("无法读取录像，请转为标准 MP4 后重试")
        duration = frame_count / fps if frame_count > 0 else 0.
        if duration <= 0:
            raise RuntimeError("无法读取录像时长。")
        coarse_step = COARSE_STEP_SEC[mode]
        coarse = Tracker(mode, sample_period=coarse_step, collect_seeds=True)
        half_frame = .5 / max(1., fps)
        sampler = TimeGridSampler(0., duration, coarse_step, half_frame)
        frame_no, last_update, previous_time = 0, 0., -1.
        while cap.grab():
            frame_no += 1
            nominal_time = (frame_no - 1) / fps
            if not sampler.accept(nominal_time):
                continue
            ok, image = cap.retrieve()
            if not ok:
                continue
            time_s = cap.get(cv2.CAP_PROP_POS_MSEC) / 1000
            if not math.isfinite(time_s) or time_s <= previous_time:
                time_s = nominal_time
            previous_time = time_s
            coarse.step(time_s, *inference.infer(image))
            if monotonic() - last_update >= .2:
                last_update = monotonic()
                progress(
                    min(.42, .42 * frame_no / max(1, frame_count)),
                    f"{inference.display_name()} 粗扫 · 已找到 {len(coarse.seeds)} 个复核点",
                )
        if not frame_no or frame_count > 50 and frame_no < frame_count * .95:
            raise RuntimeError("视频解码不完整，请检查原视频")
        windows = _merge_candidate_windows(coarse, duration, mode=mode)
    finally:
        cap.release()

    if not windows:
        progress(1., "粗扫没有找到靠近篮筐的候选 · 粗扫漏掉的投篮无法找回")
        return _strip_internal(_deduplicate([{**event, "source": "coarse"} for event in coarse.events]))

    refined = _refine_windows(path, fps, windows, inference, mode, progress)
    # Retain coarse-only crossings as review candidates when refinement could not
    # confirm them. These remain editable in the review screen.
    for event in coarse.events:
        if not any(abs(event["time"] - item["time"]) <= 1.5 for item in refined):
            refined.append({**event, "source": "coarse"})
    for event in refined:
        event.setdefault("source", "refined")
    result = _strip_internal(_deduplicate(refined))
    progress(1., f"分析完成 · {len(result)} 个候选 · 粗扫漏掉的投篮无法被精扫找回")
    return result
