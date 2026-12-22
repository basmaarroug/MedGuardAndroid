"""Hybrid medical NLP extractor combining Hugging Face NER, Regex, and RapidFuzz."""

from __future__ import annotations

import json
import logging
import re
import unicodedata
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

from rapidfuzz import fuzz, process

from app.schemas import DetectedMedication

logger = logging.getLogger("medguard.nlp")

DEFAULT_DATA_DIR = Path(__file__).resolve().parent.parent / "data"

# Regex for dosages (supports French comma decimals, e.g. "1,5 g", "500 mg", "100 µg")
DOSAGE_PATTERN = re.compile(
    r"(?P<val>\d+(?:[.,]\d+)?)\s*(?P<unit>mg|g|ml|mcg|µg|ug|ui)\b",
    flags=re.IGNORECASE,
)

# Regex for explicit daily frequency
FREQ_TIMES_PATTERN = re.compile(
    r"(?P<count>\d+)\s*(?:x|fois)\s*(?:par\s*jour|/\s*j(?:our)?|/\s*d(?:ay)?)",
    flags=re.IGNORECASE,
)
FREQ_HOURS_PATTERN = re.compile(
    r"(?:toutes\s+les\s+|every\s+|q)(?P<hours>\d{1,2})\s*h(?:eures?|ours?)?",
    flags=re.IGNORECASE,
)
POSOLOGY_GRID_PATTERN = re.compile(r"\b(?P<m>[0-4])\s*[-/]\s*(?P<n>[0-4])\s*[-/]\s*(?P<s>[0-4])\b")
INTAKE_UNITS_PATTERN = re.compile(
    r"(?P<units>\d+)\s*(?:cp|comprim[ée]s?|g[ée]lules?|sachets?|tablets?|capsules?|caps)\b",
    flags=re.IGNORECASE,
)

MOMENT_KEYWORDS: Dict[str, str] = {
    "matin": "morning",
    "morning": "morning",
    "dejeuner": "midday",
    "déjeuner": "midday",
    "midi": "midday",
    "noon": "midday",
    "lunch": "midday",
    "soir": "evening",
    "diner": "evening",
    "dîner": "evening",
    "evening": "evening",
    "dinner": "evening",
    "coucher": "bedtime",
    "bedtime": "bedtime",
    "nuit": "bedtime",
    "night": "bedtime",
}

OCR_CHAR_FIXES = str.maketrans({"0": "o", "1": "l", "5": "s", "4": "a", "8": "b"})


def _strip_accents(text: str) -> str:
    nfkd = unicodedata.normalize("NFKD", text)
    return "".join(ch for ch in nfkd if not unicodedata.combining(ch))


def _normalize_for_match(text: str) -> str:
    lowered = _strip_accents(text.lower())
    return re.sub(r"[^a-z0-9\-\s]", " ", lowered).strip()


def convert_to_mg(value: Optional[float], unit: Optional[str]) -> Optional[float]:
    """Convert dosage value + unit to milligrams when mass-convertible."""
    if value is None or unit is None:
        return None
    u = unit.lower()
    if u == "mg":
        return round(value, 4)
    if u == "g":
        return round(value * 1000.0, 4)
    if u in {"mcg", "µg", "ug"}:
        return round(value / 1000.0, 6)
    return None


class MedicalNLPExtractor:
    """Extracts structured medications, dosages, and schedules from OCR text."""

    NER_MODEL_NAME = "d4data/biomedical-ner-all"

    def __init__(
        self,
        data_dir: Path = DEFAULT_DATA_DIR,
        enable_ner: bool = True,
        ner_pipeline: Optional[Any] = None,
    ) -> None:
        self.data_dir = Path(data_dir)
        self.enable_ner = enable_ner
        self._ner_pipeline = ner_pipeline
        self._ner_load_attempted = ner_pipeline is not None

        brands_file = self.data_dir / "brands_to_dci.json"
        if not brands_file.exists():
            raise FileNotFoundError(
                f"Missing {brands_file}. Run `python data/build_dataset.py` first."
            )

        payload = json.loads(brands_file.read_text(encoding="utf-8"))
        self.molecules_meta: Dict[str, Dict[str, Any]] = payload["molecules"]
        raw_lookup: Dict[str, str] = payload["flat_lookup"]

        # Build accent-stripped lookup alongside exact lookup for robust OCR matching
        self.alias_to_dci: Dict[str, str] = {}
        for alias, dci in raw_lookup.items():
            self.alias_to_dci[alias.lower()] = dci
            self.alias_to_dci[_strip_accents(alias.lower())] = dci

        self._long_aliases = [a for a in self.alias_to_dci if len(a) >= 4]
        self._short_aliases = [a for a in self.alias_to_dci if len(a) < 4]

    def _get_ner_pipeline(self) -> Optional[Any]:
        """Lazily load d4data/biomedical-ner-all with safe fallback if offline."""
        if not self.enable_ner:
            return None
        if not self._ner_load_attempted:
            self._ner_load_attempted = True
            try:
                from transformers import pipeline

                logger.info("Loading Hugging Face biomedical NER model: %s", self.NER_MODEL_NAME)
                self._ner_pipeline = pipeline(
                    "token-classification",
                    model=self.NER_MODEL_NAME,
                    aggregation_strategy="simple",
                )
            except Exception as exc:  # pragma: no cover - environment dependent
                logger.warning(
                    "Could not load HF NER model %s (%s). Continuing with Regex + RapidFuzz pipeline.",
                    self.NER_MODEL_NAME,
                    exc,
                )
                self._ner_pipeline = None
        return self._ner_pipeline

    def _run_ner_candidates(self, text: str) -> List[str]:
        """Extract candidate medication entity spans using d4data/biomedical-ner-all."""
        ner = self._get_ner_pipeline()
        if ner is None or not text.strip():
            return []
        try:
            entities = ner(text[:1500])
            candidates: List[str] = []
            for ent in entities:
                group = str(ent.get("entity_group", "")).lower()
                word = str(ent.get("word", "")).strip(" ,.;:-")
                if any(tag in group for tag in ("med", "drug", "chem")) and len(word) >= 3:
                    candidates.append(word)
            return candidates
        except Exception as exc:  # pragma: no cover
            logger.warning("NER inference failed: %s", exc)
            return []

    def resolve_medication_name(
        self, candidate: str, score_cutoff: int = 82
    ) -> Optional[Tuple[str, str, float]]:
        """Map a noisy OCR token or commercial brand name to (canonical_dci, matched_brand, confidence)."""
        cleaned = _normalize_for_match(candidate)
        if not cleaned or len(cleaned) < 2:
            return None

        # 1. Exact dictionary match
        if cleaned in self.alias_to_dci:
            return self.alias_to_dci[cleaned], cleaned, 0.99

        # 2. Exact match for short words (e.g., "fer") without fuzzy false positives
        for short_alias in self._short_aliases:
            if re.search(rf"\b{re.escape(short_alias)}\b", cleaned):
                return self.alias_to_dci[short_alias], short_alias, 0.95

        # 3. Fuzzy match against long aliases (len >= 4)
        variants = [cleaned, cleaned.translate(OCR_CHAR_FIXES)]
        best_match: Optional[Tuple[str, float, str]] = None
        for variant in variants:
            if len(variant) < 4:
                continue
            res = process.extractOne(
                variant,
                self._long_aliases,
                scorer=fuzz.ratio,
                score_cutoff=score_cutoff,
            )
            if res is not None:
                matched_alias, score, _ = res
                if best_match is None or score > best_match[1]:
                    best_match = (matched_alias, float(score), variant)

        if best_match is not None:
            matched_alias, score, _ = best_match
            return self.alias_to_dci[matched_alias], matched_alias, round(score / 100.0, 3)

        return None

    @staticmethod
    def extract_dosage(text: str) -> Tuple[Optional[float], Optional[str], Optional[float]]:
        """Extract first dosage tuple (value, normalized_unit, mg_equivalent) from text."""
        match = DOSAGE_PATTERN.search(text)
        if not match:
            return None, None, None

        raw_val = match.group("val").replace(",", ".")
        value = float(raw_val)
        raw_unit = match.group("unit").lower()
        if raw_unit in {"µg", "ug"}:
            unit = "mcg"
        else:
            unit = raw_unit

        mg_val = convert_to_mg(value, unit)
        return value, unit, mg_val

    @staticmethod
    def extract_frequency_and_moments(text: str) -> Tuple[int, List[str]]:
        """Extract daily intake frequency and explicit moments (matin/midi/soir/coucher)."""
        lowered = _strip_accents(text.lower())

        # Check posology grid e.g. 1-0-1 or 1/1/1
        grid_match = POSOLOGY_GRID_PATTERN.search(lowered)
        if grid_match:
            m, n, s = int(grid_match.group("m")), int(grid_match.group("n")), int(grid_match.group("s"))
            moments: List[str] = []
            if m > 0:
                moments.append("matin")
            if n > 0:
                moments.append("midi")
            if s > 0:
                moments.append("soir")
            total = m + n + s
            if total > 0:
                return min(total, 12), moments

        # Check moment keywords
        moments_found: List[str] = []
        for kw, canonical_moment in MOMENT_KEYWORDS.items():
            kw_ascii = _strip_accents(kw)
            if re.search(rf"\b{re.escape(kw_ascii)}\b", lowered):
                if canonical_moment not in moments_found:
                    moments_found.append(canonical_moment)

        # Check explicit frequency expressions
        times_match = FREQ_TIMES_PATTERN.search(lowered)
        if times_match:
            freq = max(1, min(int(times_match.group("count")), 12))
            return freq, moments_found

        hours_match = FREQ_HOURS_PATTERN.search(lowered)
        if hours_match:
            hours = int(hours_match.group("hours"))
            if hours > 0:
                return max(1, min(24 // hours, 12)), moments_found

        if re.search(r"\bbid\b", lowered):
            return 2, moments_found or ["matin", "soir"]
        if re.search(r"\btid\b", lowered):
            return 3, moments_found or ["matin", "midi", "soir"]
        if re.search(r"\bqid\b", lowered):
            return 4, moments_found
        if re.search(r"\bqd\b", lowered):
            return 1, moments_found or ["matin"]

        if moments_found:
            return len(moments_found), moments_found

        return 1, []

    def _find_medications_in_segment(
        self, segment: str, ner_candidates: List[str]
    ) -> List[Tuple[str, str, str, float]]:
        """Find all (raw_span, canonical_dci, matched_brand, confidence) in a text segment."""
        found: List[Tuple[str, str, str, float]] = []
        seen_dcis_in_segment: set[str] = set()

        # 1. Check NER spans that appear in this segment
        seg_lower = segment.lower()
        for ner_span in ner_candidates:
            if ner_span.lower() in seg_lower:
                resolved = self.resolve_medication_name(ner_span)
                if resolved and resolved[0] not in seen_dcis_in_segment:
                    dci, brand, conf = resolved
                    seen_dcis_in_segment.add(dci)
                    found.append((ner_span, dci, brand, min(0.99, conf + 0.03)))

        # 2. Sliding n-gram scan (2-grams then 1-grams) for French brands/DCIs missed by English NER
        words = re.findall(r"[A-Za-zÀ-ÿ0-9\-]+", segment)
        # Try 2-grams first (e.g. "Magne B6", "Acide acetylsalicylique", "Sulfate ferreux")
        for n in (3, 2, 1):
            for i in range(len(words) - n + 1):
                chunk = " ".join(words[i : i + n])
                # Skip pure numbers or dosage units
                if re.fullmatch(r"\d+(?:[.,]\d+)?|mg|g|ml|mcg|ui|matin|midi|soir|coucher|jour|fois", chunk.lower()):
                    continue
                resolved = self.resolve_medication_name(chunk)
                if resolved:
                    dci, brand, conf = resolved
                    if dci not in seen_dcis_in_segment:
                        seen_dcis_in_segment.add(dci)
                        found.append((chunk, dci, brand, conf))

        return found

    def extract_from_texts(
        self, ocr_texts: List[str], source_names: Optional[List[str]] = None
    ) -> List[DetectedMedication]:
        """Extract structured DetectedMedication items from a list of OCR texts."""
        detected: List[DetectedMedication] = []
        sources = source_names or [f"image_{idx + 1}" for idx in range(len(ocr_texts))]

        for text, source_name in zip(ocr_texts, sources):
            if not text or not text.strip():
                continue

            ner_candidates = self._run_ner_candidates(text)
            lines = [ln.strip() for ln in text.splitlines() if ln.strip()]

            idx = 0
            while idx < len(lines):
                line = lines[idx]
                meds_on_line = self._find_medications_in_segment(line, ner_candidates)
                if not meds_on_line:
                    idx += 1
                    continue

                # Check if posology/dosage spills over onto the immediate next line
                context_text = line
                consumed_next = False
                if idx + 1 < len(lines):
                    next_line = lines[idx + 1]
                    if not self._find_medications_in_segment(next_line, ner_candidates):
                        has_posology = bool(
                            DOSAGE_PATTERN.search(next_line)
                            or FREQ_TIMES_PATTERN.search(next_line)
                            or POSOLOGY_GRID_PATTERN.search(next_line)
                            or any(kw in _strip_accents(next_line.lower()) for kw in MOMENT_KEYWORDS)
                        )
                        if has_posology:
                            context_text = f"{line} {next_line}"
                            consumed_next = True

                dosage_val, dosage_unit, dosage_mg = self.extract_dosage(context_text)
                freq, moments = self.extract_frequency_and_moments(context_text)

                # Account for multi-tablet intake per moment (e.g. "2 comprimés matin et soir")
                intake_match = INTAKE_UNITS_PATTERN.search(context_text)
                units_per_intake = 1
                if intake_match:
                    units_per_intake = max(1, min(int(intake_match.group("units")), 6))

                daily_total_mg: Optional[float] = None
                if dosage_mg is not None:
                    daily_total_mg = round(dosage_mg * units_per_intake * freq, 4)

                for raw_span, dci, brand, conf in meds_on_line:
                    meta = self.molecules_meta.get(dci, {})
                    display_name = meta.get("display_name", dci.replace("_", " ").title())
                    detected.append(
                        DetectedMedication(
                            raw_name=raw_span,
                            canonical_dci=dci,
                            display_name=display_name,
                            brand_matched=brand,
                            dosage_value=dosage_val,
                            dosage_unit=dosage_unit,  # type: ignore[arg-type]
                            dosage_mg=dosage_mg,
                            frequency_per_day=freq,
                            moments=moments,  # type: ignore[arg-type]
                            daily_total_mg=daily_total_mg,
                            confidence=conf,
                            source_image=source_name,
                            needs_review=(conf < 0.88 or dosage_val is None),
                        )
                    )

                idx += 2 if consumed_next else 1

        return self._deduplicate_identical_detections(detected)

    @staticmethod
    def _deduplicate_identical_detections(
        medications: List[DetectedMedication],
    ) -> List[DetectedMedication]:
        """Deduplicate exact same brand+dosage+frequency scanned twice across photos,
        while preserving distinct brands of the SAME DCI (e.g. Doliprane + Efferalgan)
        so duplicate/overdose detection still triggers."""
        unique: List[DetectedMedication] = []
        seen_keys: set[Tuple[str, str, Optional[float], int]] = set()
        for med in medications:
            key = (
                med.canonical_dci,
                (med.brand_matched or med.raw_name).lower(),
                med.dosage_mg,
                med.frequency_per_day,
            )
            if key not in seen_keys:
                seen_keys.add(key)
                unique.append(med)
        return unique
