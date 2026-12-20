"""Re-export the pinned BHE YOLOv8n checkpoint for HoopCut's ONNX Runtime path."""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]
EXPECTED_SHA256 = "40f3e596652a427ba290b3f72384e49aed12caf1a8ae41beaef4a8fffcf09fa3"


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--weights",
        type=Path,
        default=ROOT / "models" / "yolov8n_ball_hoop.pt",
        help="BHE YOLOv8n ball/hoop checkpoint.",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=ROOT / "models" / "yolov8n_ball_hoop.onnx",
        help="Static 640x640 ONNX output for ONNX Runtime.",
    )
    args = parser.parse_args()
    weights = args.weights.resolve()
    output = args.output.resolve()
    if not weights.is_file():
        raise SystemExit(f"Missing checkpoint: {weights}")
    actual_hash = sha256(weights)
    if actual_hash != EXPECTED_SHA256:
        raise SystemExit(
            f"Unexpected YOLO checkpoint SHA-256 {actual_hash}; "
            "see models/YOLOv8n-BHE.txt before exporting a replacement."
        )
    try:
        import onnx
        from ultralytics import YOLO
    except ImportError as exc:
        raise SystemExit(
            "Install ultralytics==8.1.46 and onnx==1.16.2 in the export environment."
        ) from exc

    detector = YOLO(str(weights), task="detect")
    names = {int(key): str(value) for key, value in detector.names.items()}
    if names != {0: "ball", 1: "hoop"}:
        raise SystemExit(f"Checkpoint classes changed: {names}")
    exported = Path(detector.export(
        format="onnx",
        imgsz=640,
        batch=1,
        dynamic=False,
        simplify=False,
        opset=12,
        nms=False,
    )).resolve()
    if exported != output:
        output.parent.mkdir(parents=True, exist_ok=True)
        exported.replace(output)

    model = onnx.load(str(output))
    onnx.checker.check_model(model)
    inputs = [[dim.dim_value for dim in value.type.tensor_type.shape.dim]
              for value in model.graph.input]
    outputs = [[dim.dim_value for dim in value.type.tensor_type.shape.dim]
               for value in model.graph.output]
    if inputs != [[1, 3, 640, 640]] or outputs != [[1, 6, 8400]]:
        raise SystemExit(f"Unexpected ONNX signature: inputs={inputs}, outputs={outputs}")
    print(f"Saved {output} ({output.stat().st_size} bytes)")
    print(f"SHA-256 {sha256(output)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
