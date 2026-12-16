"""Lightweight webcam-position detection using OpenCV's bundled Haar cascade."""

from __future__ import annotations

from pathlib import Path

if __package__:
    from .cut_clips import Facecam
else:
    from cut_clips import Facecam


def detect_facecam(video: Path) -> Facecam | None:
    """Sample five frames and return the strongest face detection near a corner."""
    try:
        import cv2
    except ImportError:
        return None

    capture = cv2.VideoCapture(str(video))
    if not capture.isOpened():
        capture.release()
        return None
    frame_count = int(capture.get(cv2.CAP_PROP_FRAME_COUNT))
    if frame_count <= 0:
        capture.release()
        return None

    classifier = cv2.CascadeClassifier(
        str(Path(cv2.data.haarcascades) / "haarcascade_frontalface_default.xml")
    )
    if classifier.empty():
        capture.release()
        return None

    detections: list[tuple[int, Facecam]] = []
    try:
        for fraction in (0.15, 0.325, 0.5, 0.675, 0.85):
            capture.set(cv2.CAP_PROP_POS_FRAMES, int(frame_count * fraction))
            found, frame = capture.read()
            if not found:
                continue
            height, width = frame.shape[:2]
            if width <= 0 or height <= 0:
                continue
            gray = cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY)
            for x, y, box_width, box_height in classifier.detectMultiScale(
                gray, scaleFactor=1.1, minNeighbors=5, minSize=(40, 40)
            ):
                center_x = (x + box_width / 2) / width
                center_y = (y + box_height / 2) / height
                near_horizontal_edge = center_x < 0.4 or center_x > 0.6
                near_vertical_edge = center_y < 0.4 or center_y > 0.6
                if not (near_horizontal_edge and near_vertical_edge):
                    continue
                detections.append(
                    (
                        box_width * box_height,
                        (
                            max(0.0, x / width - 0.04),
                            max(0.0, y / height - 0.04),
                            min(1.0, (box_width / width) * 1.8),
                            min(1.0, (box_height / height) * 1.8),
                        ),
                    )
                )
    finally:
        capture.release()

    if not detections:
        return None
    _area, facecam = max(detections, key=lambda detection: detection[0])
    x, y, box_width, box_height = facecam
    return x, y, min(box_width, 1.0 - x), min(box_height, 1.0 - y)
