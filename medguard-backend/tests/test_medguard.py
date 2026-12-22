"""Comprehensive unit and API integration tests for MedGuard AI Backend."""

from __future__ import annotations

import json
from pathlib import Path
from typing import Any, List, Tuple

import cv2
import numpy as np
from fastapi.testclient import TestClient

from app.knowledge_graph import MedicalKnowledgeGraph
from app.main import MedGuardContainer, create_app
from app.nlp_extractor import MedicalNLPExtractor
from app.ocr_engine import OCREngine
from app.scheduler import SmartMedicationScheduler
from app.schemas import DetectedMedication, PatientProfile

DATA_DIR = Path(__file__).resolve().parent.parent / "data"


class FakeEasyOCRReader:
    """Deterministic EasyOCR stub returning bounding boxes + text for API tests."""

    def __init__(self, lines: List[str]) -> None:
        self.lines = lines

    def readtext(self, image: np.ndarray, detail: int = 1, paragraph: bool = False) -> List[Tuple[Any, str, float]]:
        detections = []
        for idx, text in enumerate(self.lines):
            y = 40 + idx * 50
            bbox = [[20, y], [500, y], [500, y + 30], [20, y + 30]]
            detections.append((bbox, text, 0.94))
        return detections


def _make_dummy_png_bytes() -> bytes:
    img = np.full((240, 640, 3), 245, dtype=np.uint8)
    cv2.putText(img, "Rx MedGuard Test", (30, 120), cv2.FONT_HERSHEY_SIMPLEX, 1.0, (20, 20, 20), 2)
    ok, buf = cv2.imencode(".png", img)
    assert ok
    return buf.tobytes()


def test_opencv_preprocessing_produces_enhanced_grayscale() -> None:
    raw_bytes = _make_dummy_png_bytes()
    decoded = OCREngine.decode_image(raw_bytes)
    preprocessed = OCREngine.preprocess_image(decoded)
    assert preprocessed.ndim == 2
    assert preprocessed.shape[1] >= 1000


def test_nlp_fuzzy_ocr_correction_and_brand_mapping() -> None:
    nlp = MedicalNLPExtractor(data_dir=DATA_DIR, enable_ner=False)
    sample_ocr = [
        "D0LIPR4NE 1000 mg - 1 comprimé matin, midi et soir\n"
        "EFFERALGAN 1 g - 2x/jour\n"
        "LEV0THYROX 75 mcg le matin\n"
        "TARDYFERON 80 mg le matin\n"
    ]
    meds = nlp.extract_from_texts(sample_ocr, source_names=["ord1.png"])
    dcis = [m.canonical_dci for m in meds]

    assert dcis.count("paracetamol") == 2  # Doliprane + Efferalgan preserved for duplicate check
    assert "levothyroxine" in dcis
    assert "ferrous_sulfate" in dcis

    levo = next(m for m in meds if m.canonical_dci == "levothyroxine")
    assert levo.dosage_value == 75.0
    assert levo.dosage_unit == "mcg"
    assert levo.dosage_mg == 0.075
    assert levo.moments == ["matin"]


def test_knowledge_graph_overdose_and_high_ddi_scoring() -> None:
    kg = MedicalKnowledgeGraph(data_dir=DATA_DIR)
    meds = [
        DetectedMedication(
            raw_name="Doliprane",
            canonical_dci="paracetamol",
            dosage_value=1000.0,
            dosage_unit="mg",
            dosage_mg=1000.0,
            frequency_per_day=3,
            moments=["matin", "midi", "soir"],
        ),
        DetectedMedication(
            raw_name="Efferalgan",
            canonical_dci="paracetamol",
            dosage_value=1000.0,
            dosage_unit="mg",
            dosage_mg=1000.0,
            frequency_per_day=2,
            moments=["matin", "soir"],
        ),
        DetectedMedication(
            raw_name="Coumadine",
            canonical_dci="warfarin",
            dosage_value=5.0,
            dosage_unit="mg",
            dosage_mg=5.0,
            frequency_per_day=1,
            moments=["soir"],
        ),
        DetectedMedication(
            raw_name="Advil",
            canonical_dci="ibuprofen",
            dosage_value=400.0,
            dosage_unit="mg",
            dosage_mg=400.0,
            frequency_per_day=2,
            moments=["matin", "soir"],
        ),
    ]
    enriched = kg.enrich_medication_totals(meds)
    alerts, score, level, summary = kg.analyze(enriched)

    alert_types = {a.interaction_type for a in alerts}
    assert "DUPLICATE" in alert_types
    assert "OVERDOSE" in alert_types
    assert "PHARMACODYNAMIC" in alert_types
    assert score < 50
    assert level == "DANGER"
    assert "DANGER" in summary


def test_smart_scheduler_shifts_iron_away_from_levothyroxine() -> None:
    kg = MedicalKnowledgeGraph(data_dir=DATA_DIR)
    scheduler = SmartMedicationScheduler(kg)

    meds = [
        DetectedMedication(
            raw_name="Levothyrox",
            canonical_dci="levothyroxine",
            display_name="Lévothyroxine",
            dosage_value=75.0,
            dosage_unit="mcg",
            dosage_mg=0.075,
            frequency_per_day=1,
            moments=["matin"],
        ),
        DetectedMedication(
            raw_name="Tardyferon",
            canonical_dci="ferrous_sulfate",
            display_name="Fer (Sulfate ferreux)",
            dosage_value=80.0,
            dosage_unit="mg",
            dosage_mg=80.0,
            frequency_per_day=1,
            moments=["matin"],
        ),
    ]

    schedule = scheduler.generate_schedule(meds)
    assert len(schedule) == 2

    levo_item = next(s for s in schedule if s.canonical_dci == "levothyroxine")
    iron_item = next(s for s in schedule if s.canonical_dci == "ferrous_sulfate")

    assert levo_item.scheduled_time == "08:00"
    assert levo_item.was_shifted is False
    assert iron_item.original_time == "08:00"
    assert iron_item.scheduled_time == "12:00"
    assert iron_item.was_shifted is True
    assert iron_item.shift_reason is not None
    assert "4h" in iron_item.shift_reason


def test_fastapi_endpoints_health_analyze_and_recheck() -> None:
    fake_reader = FakeEasyOCRReader(
        [
            "Levothyrox 50 mcg 1 comprimé le matin",
            "Cacit 500 mg 1 comprimé matin",
            "Doliprane 1000 mg 1-1-1",
        ]
    )
    container = MedGuardContainer(
        data_dir=DATA_DIR,
        ocr_engine=OCREngine(reader=fake_reader),
        nlp_extractor=MedicalNLPExtractor(data_dir=DATA_DIR, enable_ner=False),
    )
    client = TestClient(create_app(container))

    # 1. GET /health
    health_resp = client.get("/health")
    assert health_resp.status_code == 200
    health_data = health_resp.json()
    assert health_data["status"] == "healthy"
    assert health_data["graph_edges"] >= 20

    # 2. POST /api/analyze-images
    png_bytes = _make_dummy_png_bytes()
    analyze_resp = client.post(
        "/api/analyze-images",
        files=[("files", ("ordonnance.png", png_bytes, "image/png"))],
    )
    assert analyze_resp.status_code == 200
    body = analyze_resp.json()
    assert body["status"] == "ok"
    assert len(body["medications"]) == 3

    calcium_sched = next(s for s in body["schedule"] if s["canonical_dci"] == "calcium")
    assert calcium_sched["was_shifted"] is True
    assert calcium_sched["scheduled_time"] == "12:00"

    # 3. POST /api/recheck (user manually adds Efferalgan 1000 mg 2x/j)
    edited_meds = body["medications"] + [
        {
            "raw_name": "Efferalgan",
            "canonical_dci": "paracetamol",
            "dosage_value": 1000.0,
            "dosage_unit": "mg",
            "frequency_per_day": 2,
            "moments": ["matin", "soir"],
        }
    ]
    recheck_resp = client.post("/api/recheck", json={"medications": edited_meds})
    assert recheck_resp.status_code == 200
    recheck_body = recheck_resp.json()
    types = {a["interaction_type"] for a in recheck_body["alerts"]}
    assert "DUPLICATE" in types
    assert "OVERDOSE" in types
    assert recheck_body["safety_score"] < body["safety_score"]


def test_recheck_reresolves_edited_brand_and_validates_bad_uploads() -> None:
    container = MedGuardContainer(
        data_dir=DATA_DIR,
        ocr_engine=OCREngine(reader=FakeEasyOCRReader([])),
        nlp_extractor=MedicalNLPExtractor(data_dir=DATA_DIR, enable_ner=False),
    )
    client = TestClient(create_app(container))

    # Empty image payload -> 400
    bad_resp = client.post(
        "/api/analyze-images",
        files=[("files", ("empty.png", b"", "image/png"))],
    )
    assert bad_resp.status_code == 400

    # Image with unreadable / non-medication text -> no_medications_found
    empty_text_container = MedGuardContainer(
        data_dir=DATA_DIR,
        ocr_engine=OCREngine(reader=FakeEasyOCRReader(["Bonjour merci"])),
        nlp_extractor=MedicalNLPExtractor(data_dir=DATA_DIR, enable_ner=False),
    )
    empty_client = TestClient(create_app(empty_text_container))
    no_med_resp = empty_client.post(
        "/api/analyze-images",
        files=[("files", ("blank.png", _make_dummy_png_bytes(), "image/png"))],
    )
    assert no_med_resp.status_code == 200
    assert no_med_resp.json()["status"] == "no_medications_found"
    assert no_med_resp.json()["medications"] == []

    # User edits raw_name to Coumadine + Advil -> HIGH alert
    recheck_resp = client.post(
        "/api/recheck",
        json={
            "medications": [
                {
                    "raw_name": "Coumadine",
                    "canonical_dci": "unknown",
                    "dosage_value": 5.0,
                    "dosage_unit": "mg",
                    "frequency_per_day": 1,
                    "moments": ["soir"],
                },
                {
                    "raw_name": "Advil",
                    "canonical_dci": "ibuprofen",
                    "dosage_value": 400.0,
                    "dosage_unit": "mg",
                    "frequency_per_day": 2,
                    "moments": ["matin", "soir"],
                },
            ]
        },
    )
    assert recheck_resp.status_code == 200
    data = recheck_resp.json()
    warfarin_med = next(m for m in data["medications"] if m["raw_name"] == "Coumadine")
    assert warfarin_med["canonical_dci"] == "warfarin"
    assert any(a["severity"] == "HIGH" for a in data["alerts"])


def test_build_dataset_offline_generates_valid_json(tmp_path: Path) -> None:
    from data.build_dataset import build_datasets

    stats = build_datasets(use_openfda=False, output_dir=tmp_path)
    assert stats["molecules_count"] >= 25
    assert stats["interactions_count"] >= 20
    assert (tmp_path / "brands_to_dci.json").exists()
    assert (tmp_path / "interactions.json").exists()
    assert (tmp_path / "max_daily_doses.json").exists()
    loaded = json.loads((tmp_path / "interactions.json").read_text(encoding="utf-8"))
    assert isinstance(loaded, list) and len(loaded) == stats["interactions_count"]


def test_knowledge_graph_patient_profile_allergies_and_conditions() -> None:
    kg = MedicalKnowledgeGraph(data_dir=DATA_DIR)

    # 1. Penicillin allergy vs Amoxicilline + Pregnancy/Renal vs Ibuprofène
    meds = [
        DetectedMedication(
            raw_name="Clamoxyl",
            canonical_dci="amoxicillin",
            dosage_value=500.0,
            dosage_unit="mg",
            dosage_mg=500.0,
            frequency_per_day=3,
        ),
        DetectedMedication(
            raw_name="Advil",
            canonical_dci="ibuprofen",
            dosage_value=400.0,
            dosage_unit="mg",
            dosage_mg=400.0,
            frequency_per_day=2,
        ),
    ]
    profile = PatientProfile(
        allergies=["Pénicilline", "Aspirine"],
        is_pregnant=True,
        renal_insufficiency=True,
    )
    alerts, score, level, _ = kg.evaluate(meds, patient_profile=profile)

    assert all(a.severity == "HIGH" for a in alerts)
    types = {a.interaction_type for a in alerts}
    assert "ALLERGY" in types
    assert "PATIENT_CONTRAINDICATION" in types
    titles = " | ".join(a.title for a in alerts)
    assert "Pénicilline" in titles
    assert "Aspirine" in titles
    assert "Grossesse" in titles
    assert "Insuffisance rénale" in titles
    assert score == 0
    assert level == "DANGER"

    # Base graph must remain untouched across evaluations
    assert "PATIENT_PROFILE" not in kg.graph.nodes


def test_analyze_images_and_recheck_with_patient_profile() -> None:
    fake_reader = FakeEasyOCRReader(
        [
            "Clamoxyl 1 g 2x/jour",
            "Advil 400 mg matin et soir",
        ]
    )
    container = MedGuardContainer(
        data_dir=DATA_DIR,
        ocr_engine=OCREngine(reader=fake_reader),
        nlp_extractor=MedicalNLPExtractor(data_dir=DATA_DIR, enable_ner=False),
    )
    client = TestClient(create_app(container))

    # 1. Without profile -> SAFE (no DDI between amoxicillin and ibuprofen)
    resp_clean = client.post(
        "/api/analyze-images",
        files=[("files", ("ord.png", _make_dummy_png_bytes(), "image/png"))],
    )
    assert resp_clean.status_code == 200
    assert resp_clean.json()["safety_score"] == 100

    # 2. With Penicillin allergy + Renal insufficiency -> HIGH alerts + lowered score
    profile_json = json.dumps(
        {
            "allergies": ["Pénicilline"],
            "is_pregnant": False,
            "renal_insufficiency": True,
        }
    )
    resp_profile = client.post(
        "/api/analyze-images",
        files=[("files", ("ord.png", _make_dummy_png_bytes(), "image/png"))],
        data={"patient_profile": profile_json},
    )
    assert resp_profile.status_code == 200
    body = resp_profile.json()
    assert body["safety_score"] <= 30
    assert body["safety_level"] == "DANGER"
    assert any(a["interaction_type"] == "ALLERGY" and a["severity"] == "HIGH" for a in body["alerts"])
    assert any(
        a["interaction_type"] == "PATIENT_CONTRAINDICATION" and a["severity"] == "HIGH"
        for a in body["alerts"]
    )

    # 3. /api/recheck with patient_profile (free-text allergy "Doliprane")
    recheck_resp = client.post(
        "/api/recheck",
        json={
            "medications": [
                {
                    "raw_name": "Doliprane",
                    "canonical_dci": "paracetamol",
                    "dosage_value": 500.0,
                    "dosage_unit": "mg",
                    "frequency_per_day": 1,
                }
            ],
            "patient_profile": {
                "allergies": ["Doliprane"],
                "is_pregnant": False,
                "renal_insufficiency": False,
            },
        },
    )
    assert recheck_resp.status_code == 200
    recheck_body = recheck_resp.json()
    assert recheck_body["safety_score"] == 65
    assert any(a["interaction_type"] == "ALLERGY" for a in recheck_body["alerts"])


