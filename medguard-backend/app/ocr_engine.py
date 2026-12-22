"""Computer Vision & OCR engine using OpenCV preprocessing and EasyOCR."""

from __future__ import annotations

import logging
from dataclasses import dataclass
from typing import Any, List, Optional, Tuple

import cv2
import numpy as np

logger = logging.getLogger("medguard.ocr")


@dataclass
class OCRLine:
    """Single recognized text line with bounding box and confidence."""

    text: str
    confidence: float
    y_center: float
    x_left: float


@dataclass
class OCRResult:
    """Aggregated OCR output for one image."""

    filename: str
    full_text: str
    lines: List[OCRLine]
    avg_confidence: float


class OCREngine:
    """OpenCV preprocessing + EasyOCR text extractor for prescriptions and drug boxes."""

    def __init__(
        self,
        languages: Optional[List[str]] = None,
        gpu: bool = False,
        reader: Optional[Any] = None,
    ) -> None:
        self.languages = languages or ["fr", "en"]
        self.gpu = gpu
        self._reader = reader

    def _get_reader(self) -> Any:
        """Lazily initialize EasyOCR reader to keep startup fast and testable."""
        if self._reader is None:
            import easyocr

            logger.info("Initializing EasyOCR reader for languages=%s (gpu=%s)", self.languages, self.gpu)
            self._reader = easyocr.Reader(self.languages, gpu=self.gpu)
        return self._reader

    @staticmethod
    def decode_image(image_bytes: bytes) -> np.ndarray:
        """Decode raw image bytes into an OpenCV BGR ndarray."""
        if not image_bytes:
            raise ValueError("Empty image payload received.")
        np_buffer = np.frombuffer(image_bytes, dtype=np.uint8)
        image = cv2.imdecode(np_buffer, cv2.IMREAD_COLOR)
        if image is None:
            raise ValueError("Unable to decode image bytes (unsupported or corrupted format).")
        return image

    @staticmethod
    def preprocess_image(image: np.ndarray) -> np.ndarray:
        """Enhance prescription/box readability with OpenCV:
        1. Upscale small images (< 1000 px width) for crisp character edges.
        2. Convert to grayscale.
        3. Apply Non-Local Means denoising to reduce camera sensor noise.
        4. Apply CLAHE (Contrast Limited Adaptive Histogram Equalization) for uneven lighting.
        """
        height, width = image.shape[:2]
        if width < 1000:
            scale = 1000.0 / max(width, 1)
            image = cv2.resize(
                image,
                (int(width * scale), int(height * scale)),
                interpolation=cv2.INTER_CUBIC,
            )

        gray = cv2.cvtColor(image, cv2.COLOR_BGR2GRAY) if len(image.shape) == 3 else image

        denoised = cv2.fastNlMeansDenoising(
            gray,
            None,
            h=10,
            templateWindowSize=7,
            searchWindowSize=21,
        )

        clahe = cv2.createCLAHE(clipLimit=2.0, tileGridSize=(8, 8))
        enhanced = clahe.apply(denoised)
        return enhanced

    @staticmethod
    def _sort_and_group_lines(raw_detections: List[Tuple[Any, str, float]]) -> List[OCRLine]:
        """Sort EasyOCR detections in natural top-to-bottom, left-to-right reading order."""
        parsed: List[OCRLine] = []
        for bbox, text, conf in raw_detections:
            cleaned = " ".join(text.split()).strip()
            if not cleaned:
                continue
            ys = [pt[1] for pt in bbox]
            xs = [pt[0] for pt in bbox]
            parsed.append(
                OCRLine(
                    text=cleaned,
                    confidence=float(conf),
                    y_center=sum(ys) / len(ys),
                    x_left=min(xs),
                )
            )

        parsed.sort(key=lambda item: (round(item.y_center / 18.0), item.x_left))
        return parsed

    def extract_text(self, image_bytes: bytes, filename: str = "upload.jpg") -> OCRResult:
        """Preprocess image bytes and run EasyOCR text extraction."""
        image = self.decode_image(image_bytes)
        preprocessed = self.preprocess_image(image)
        reader = self._get_reader()

        # paragraph=False preserves individual line coordinates for accurate posology pairing
        raw_detections = reader.readtext(preprocessed, detail=1, paragraph=False)
        lines = self._sort_and_group_lines(raw_detections)

        if not lines:
            return OCRResult(
                filename=filename,
                full_text="",
                lines=[],
                avg_confidence=0.0,
            )

        full_text = "\n".join(line.text for line in lines)
        avg_conf = sum(line.confidence for line in lines) / len(lines)
        return OCRResult(
            filename=filename,
            full_text=full_text,
            lines=lines,
            avg_confidence=round(avg_conf, 4),
        )
