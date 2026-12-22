"""FastAPI application entry point for MedGuard AI Backend."""

from __future__ import annotations

import io
import json
import logging
import time
from datetime import datetime
from pathlib import Path
from typing import Any, List, Literal, Optional
from xml.sax.saxutils import escape

import edge_tts
from fastapi import FastAPI, File, Form, HTTPException, UploadFile
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import Response
from pydantic import BaseModel, ValidationError
from reportlab.lib.pagesizes import A4
from reportlab.lib.styles import getSampleStyleSheet
from reportlab.platypus import Paragraph, SimpleDocTemplate, Spacer, Table

from app.knowledge_graph import MedicalKnowledgeGraph
from app.nlp_extractor import MedicalNLPExtractor, convert_to_mg
from app.ocr_engine import OCREngine
from app.scheduler import SmartMedicationScheduler
from app.schemas import (
    AnalysisResponse,
    DetectedMedication,
    HealthResponse,
    PatientProfile,
    RecheckRequest,
)

logging.basicConfig(level=logging.INFO, format="[%(levelname)s] %(name)s: %(message)s")
logger = logging.getLogger("medguard.api")

DATA_DIR = Path(__file__).resolve().parent.parent / "data"

# Natural-sounding neural voices (Microsoft Edge TTS)
VOICES = {
    "en": "en-US-JennyNeural",
}


class TtsRequest(BaseModel):
    """Payload for the text-to-speech endpoint."""

    text: str
    lang: Literal["en"] = "en"


def _safe(value: Any) -> str:
    """Convert any value to text that is safe to place inside a ReportLab Paragraph."""
    return escape(str(value))


def _alert_to_text(alert: Any) -> str:
    """Render an alert object as one readable line, whatever its fields are."""
    title = getattr(alert, "title", None)
    message = getattr(alert, "message", None) or getattr(alert, "description", None)
    severity = getattr(alert, "severity", None)

    parts = [str(p) for p in (severity, title, message) if p]
    return " - ".join(parts) if parts else str(alert)


class MedGuardContainer:
    """Holds shared AI/Graph service instances for easy dependency injection in tests."""

    def __init__(
        self,
        data_dir: Path = DATA_DIR,
        ocr_engine: Optional[OCREngine] = None,
        nlp_extractor: Optional[MedicalNLPExtractor] = None,
        knowledge_graph: Optional[MedicalKnowledgeGraph] = None,
    ) -> None:
        self.ocr_engine = ocr_engine or OCREngine(languages=["fr", "en"], gpu=False)
        self.nlp_extractor = nlp_extractor or MedicalNLPExtractor(data_dir=data_dir)
        self.knowledge_graph = knowledge_graph or MedicalKnowledgeGraph(data_dir=data_dir)
        self.scheduler = SmartMedicationScheduler(self.knowledge_graph)


def create_app(container: Optional[MedGuardContainer] = None) -> FastAPI:
    """Build and configure the FastAPI application."""
    app = FastAPI(
        title="MedGuard AI Backend",
        description=(
            "REST API for prescription and medication-box analysis using OCR, "
            "biomedical NLP, a knowledge graph, and smart scheduling."
        ),
        version="1.0.0",
    )

    app.add_middleware(
        CORSMiddleware,
        allow_origins=["*"],
        allow_credentials=True,
        allow_methods=["*"],
        allow_headers=["*"],
    )

    services = container or MedGuardContainer()
    app.state.services = services

    @app.get("/health", response_model=HealthResponse, tags=["System"])
    def health_check() -> HealthResponse:
        svc: MedGuardContainer = app.state.services
        return HealthResponse(
            status="healthy",
            service="MedGuard AI Backend",
            version="1.0.0",
            ocr_languages=svc.ocr_engine.languages,
            graph_nodes=svc.knowledge_graph.graph.number_of_nodes(),
            graph_edges=svc.knowledge_graph.graph.number_of_edges(),
            known_molecules=len(svc.knowledge_graph.molecules_meta),
        )

    @app.post("/api/analyze-images", response_model=AnalysisResponse, tags=["Analysis"])
    async def analyze_images(
        files: List[UploadFile] = File(...),
        patient_profile: Optional[str] = Form(default=None),
    ) -> AnalysisResponse:
        if not files:
            raise HTTPException(status_code=400, detail="At least one image is required.")

        parsed_profile: Optional[PatientProfile] = None
        if patient_profile and patient_profile.strip():
            try:
                parsed_profile = PatientProfile.model_validate_json(patient_profile)
            except (ValidationError, json.JSONDecodeError) as exc:
                raise HTTPException(
                    status_code=400,
                    detail=f"Invalid patient profile: {exc}",
                ) from exc

        start_time = time.perf_counter()
        svc: MedGuardContainer = app.state.services
        raw_ocr_texts: List[str] = []
        source_names: List[str] = []

        for upload in files:
            image_bytes = await upload.read()
            if not image_bytes:
                raise HTTPException(
                    status_code=400,
                    detail=f"The file '{upload.filename or 'unknown'}' is empty.",
                )
            try:
                ocr_res = svc.ocr_engine.extract_text(
                    image_bytes=image_bytes,
                    filename=upload.filename or "upload.jpg",
                )
            except ValueError as exc:
                raise HTTPException(status_code=400, detail=str(exc)) from exc

            raw_ocr_texts.append(ocr_res.full_text)
            source_names.append(ocr_res.filename)

        medications = svc.nlp_extractor.extract_from_texts(
            raw_ocr_texts, source_names=source_names
        )
        medications = svc.knowledge_graph.enrich_medication_totals(medications)

        alerts, safety_score, safety_level, summary = svc.knowledge_graph.evaluate(
            medications,
            patient_profile=parsed_profile,
        )
        schedule = svc.scheduler.generate_schedule(medications)
        elapsed_ms = round((time.perf_counter() - start_time) * 1000.0, 2)

        return AnalysisResponse(
            status="ok" if medications else "no_medications_found",
            raw_ocr_texts=raw_ocr_texts,
            medications=medications,
            alerts=alerts,
            schedule=schedule,
            safety_score=safety_score,
            safety_level=safety_level,
            summary=summary,
            processing_time_ms=elapsed_ms,
        )

    @app.post("/api/recheck", response_model=AnalysisResponse, tags=["Analysis"])
    def recheck_medications(payload: RecheckRequest) -> AnalysisResponse:
        start_time = time.perf_counter()
        svc: MedGuardContainer = app.state.services

        normalized_meds: List[DetectedMedication] = []
        for med in payload.medications:
            canonical_dci = med.canonical_dci
            brand_matched = med.brand_matched
            display_name = med.display_name

            # Re-resolve raw_name in case the user edited the medication name in Android
            resolved = svc.nlp_extractor.resolve_medication_name(med.raw_name)
            if resolved:
                canonical_dci, matched_brand, _ = resolved
                brand_matched = matched_brand
                meta = svc.knowledge_graph.get_molecule_metadata(canonical_dci)
                display_name = meta.get("display_name", canonical_dci.title())

            dosage_mg = med.dosage_mg
            if med.dosage_value is not None and med.dosage_unit is not None:
                dosage_mg = convert_to_mg(med.dosage_value, med.dosage_unit)

            daily_total_mg = (
                round(dosage_mg * med.frequency_per_day, 4)
                if dosage_mg is not None
                else med.daily_total_mg
            )

            normalized_meds.append(
                med.model_copy(
                    update={
                        "canonical_dci": canonical_dci,
                        "brand_matched": brand_matched,
                        "display_name": display_name,
                        "dosage_mg": dosage_mg,
                        "daily_total_mg": daily_total_mg,
                    }
                )
            )

        alerts, safety_score, safety_level, summary = svc.knowledge_graph.evaluate(
            normalized_meds,
            patient_profile=payload.patient_profile,
        )
        schedule = svc.scheduler.generate_schedule(normalized_meds)
        elapsed_ms = round((time.perf_counter() - start_time) * 1000.0, 2)

        return AnalysisResponse(
            status="ok" if normalized_meds else "no_medications_found",
            raw_ocr_texts=[],
            medications=normalized_meds,
            alerts=alerts,
            schedule=schedule,
            safety_score=safety_score,
            safety_level=safety_level,
            summary=summary,
            processing_time_ms=elapsed_ms,
        )

    @app.post("/api/tts", tags=["Audio"])
    async def generate_tts(request: TtsRequest) -> Response:
        """Receive text and return a natural-sounding MP3 audio stream."""
        text = " ".join(request.text.split())  # collapse newlines and extra spaces
        if not text:
            raise HTTPException(status_code=400, detail="Text cannot be empty.")
        if len(text) > 1500:
            raise HTTPException(
                status_code=400, detail="Text too long (max 1500 characters)."
            )

        voice = VOICES["en"]

        last_error: Optional[Exception] = None
        for attempt in range(3):  # retry: the online service sometimes returns partial audio
            try:
                communicate = edge_tts.Communicate(text, voice)
                audio = bytearray()
                async for chunk in communicate.stream():
                    if chunk["type"] == "audio":
                        audio.extend(chunk["data"])

                if len(audio) > 1000:  # reject empty or truncated results
                    return Response(
                        content=bytes(audio),
                        media_type="audio/mpeg",
                        headers={"Content-Length": str(len(audio))},
                    )
                last_error = RuntimeError("Empty or truncated audio")
            except Exception as exc:
                last_error = exc
                logger.warning("TTS attempt %d failed: %s", attempt + 1, exc)

        logger.error("TTS generation failed: %s", last_error)
        raise HTTPException(
            status_code=502, detail=f"TTS generation failed: {last_error}"
        )

    @app.post("/api/export-pdf", tags=["Report"])
    def generate_report(payload: AnalysisResponse) -> Response:
        """Build a PDF report from an analysis result, to share with a physician."""
        try:
            buffer = io.BytesIO()
            doc = SimpleDocTemplate(buffer, pagesize=A4, title="MedGuard AI Report")
            styles = getSampleStyleSheet()

            story: List[Any] = [
                Paragraph("MedGuard AI - Medication Report", styles["Title"]),
                Paragraph(datetime.now().strftime("%Y-%m-%d %H:%M"), styles["Normal"]),
                Spacer(1, 12),
                Paragraph(
                    _safe(f"Safety level: {payload.safety_level} (score: {payload.safety_score})"),
                    styles["Heading2"],
                ),
                Paragraph(_safe(payload.summary), styles["Normal"]),
                Spacer(1, 12),
                Paragraph("Medications", styles["Heading2"]),
            ]

            rows: List[List[Any]] = [
                ["Medication", "Dose (mg)", "Per day", "Daily total (mg)"]
            ]
            for med in payload.medications:
                rows.append(
                    [
                        Paragraph(_safe(med.display_name or med.raw_name), styles["Normal"]),
                        _safe(med.dosage_mg if med.dosage_mg is not None else "-"),
                        _safe(med.frequency_per_day),
                        _safe(med.daily_total_mg if med.daily_total_mg is not None else "-"),
                    ]
                )
            story.append(Table(rows, hAlign="LEFT"))

            story.append(Spacer(1, 12))
            story.append(Paragraph("Alerts", styles["Heading2"]))
            if payload.alerts:
                for alert in payload.alerts:
                    story.append(Paragraph(f"- {_safe(_alert_to_text(alert))}", styles["Normal"]))
            else:
                story.append(Paragraph("No alerts.", styles["Normal"]))

            story.append(Spacer(1, 18))
            story.append(
                Paragraph(
                    "<i>This report is generated automatically and does not replace "
                    "professional medical advice.</i>",
                    styles["Normal"],
                )
            )

            doc.build(story)
            pdf_bytes = buffer.getvalue()

            return Response(
                content=pdf_bytes,
                media_type="application/pdf",
                headers={
                    "Content-Disposition": 'attachment; filename="medguard_report.pdf"'
                },
            )
        except Exception as exc:
            logger.exception("PDF generation failed")
            raise HTTPException(
                status_code=500, detail=f"PDF generation failed: {exc}"
            ) from exc

    return app


app = create_app()