"""Strict Pydantic v2 data models for MedGuard AI."""

from __future__ import annotations

from typing import List, Literal, Optional
from uuid import uuid4

from pydantic import BaseModel, ConfigDict, Field, field_validator


SeverityLevel = Literal["HIGH", "MODERATE", "LOW"]
SafetyLevel = Literal["SAFE", "CAUTION", "DANGER"]


class DetectedMedication(BaseModel):
    """Represents a medication detected from OCR/NLP or edited by the patient."""

    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)

    id: str = Field(default_factory=lambda: uuid4().hex[:8])
    raw_name: str = Field(..., min_length=1, description="Nom brut extrait ou nom commercial")
    canonical_dci: str = Field(..., min_length=1, description="Principe actif normalisé (DCI)")
    display_name: Optional[str] = Field(default=None, description="Nom lisible de la molécule")
    brand_matched: Optional[str] = Field(default=None, description="Marque commerciale reconnue")
    dosage_value: Optional[float] = Field(default=None, gt=0, description="Valeur numérique du dosage")
    dosage_unit: Optional[Literal["mg", "g", "ml", "mcg", "ui"]] = Field(
        default=None, description="Unité du dosage"
    )
    dosage_mg: Optional[float] = Field(
        default=None, ge=0, description="Dosage unitaire converti en mg si applicable"
    )
    frequency_per_day: int = Field(
        default=1, ge=1, le=12, description="Nombre de prises par jour"
    )
    moments: List[Literal["morning", "midday", "evening", "bedtime"]] = Field(
        default_factory=list,
        description="Medication intake times (morning, midday, evening, bedtime)",
    )
    daily_total_mg: Optional[float] = Field(
        default=None, ge=0, description="Dose quotidienne totale estimée en mg"
    )
    confidence: float = Field(default=0.85, ge=0.0, le=1.0)
    source_image: Optional[str] = Field(default=None)
    needs_review: bool = Field(default=False)

    @field_validator("canonical_dci")
    @classmethod
    def normalize_dci(cls, value: str) -> str:
        return value.strip().lower().replace(" ", "_")


class InteractionAlert(BaseModel):
    """Clinical interaction, duplicate molecule, overdose, or patient contraindication alert."""

    model_config = ConfigDict(extra="forbid")

    alert_id: str = Field(default_factory=lambda: uuid4().hex[:8])
    severity: SeverityLevel
    interaction_type: Literal[
        "PHARMACODYNAMIC",
        "ABSORPTION",
        "METABOLIC",
        "OVERDOSE",
        "DUPLICATE",
        "DUPLICATE_CLASS",
        "ALLERGY",
        "PATIENT_CONTRAINDICATION",
    ]
    medications_involved: List[str] = Field(..., min_length=1)
    raw_names_involved: List[str] = Field(default_factory=list)
    title: str
    description: str
    recommendation: str
    min_spacing_hours: Optional[float] = Field(default=None, ge=0.0)


class PatientProfile(BaseModel):
    """Patient allergies and physiological conditions used for contraindication checks."""

    model_config = ConfigDict(extra="forbid")

    allergies: List[str] = Field(default_factory=list)
    is_pregnant: bool = False
    renal_insufficiency: bool = False

    @field_validator("allergies")
    @classmethod
    def clean_allergies(cls, values: List[str]) -> List[str]:
        cleaned: List[str] = []
        seen: set[str] = set()
        for item in values:
            trimmed = item.strip()
            if trimmed and trimmed.lower() not in seen:
                seen.add(trimmed.lower())
                cleaned.append(trimmed)
        return cleaned


class MedicationScheduleItem(BaseModel):
    """Single scheduled intake item for Android native reminder notifications."""

    model_config = ConfigDict(extra="forbid")

    medication_id: str
    medication_name: str
    canonical_dci: str
    dosage: str
    scheduled_time: str = Field(..., pattern=r"^\d{2}:\d{2}$")
    original_time: str = Field(..., pattern=r"^\d{2}:\d{2}$")
    was_shifted: bool = False
    shift_reason: Optional[str] = None
    instructions: Optional[str] = None


class RecheckRequest(BaseModel):
    """Payload sent by the Android client after manual medication or profile edits."""

    model_config = ConfigDict(extra="forbid")

    medications: List[DetectedMedication] = Field(..., min_length=1)
    patient_profile: Optional[PatientProfile] = Field(default=None)


class AnalysisResponse(BaseModel):
    """Full response returned by /api/analyze-images and /api/recheck."""

    model_config = ConfigDict(extra="forbid")

    status: Literal["ok", "no_medications_found"] = "ok"
    raw_ocr_texts: List[str] = Field(default_factory=list)
    medications: List[DetectedMedication] = Field(default_factory=list)
    alerts: List[InteractionAlert] = Field(default_factory=list)
    schedule: List[MedicationScheduleItem] = Field(default_factory=list)
    safety_score: int = Field(..., ge=0, le=100)
    safety_level: SafetyLevel
    summary: str
    processing_time_ms: float = Field(..., ge=0.0)


class HealthResponse(BaseModel):
    """Healthcheck response."""

    model_config = ConfigDict(extra="forbid")

    status: str
    service: str
    version: str
    ocr_languages: List[str]
    graph_nodes: int
    graph_edges: int
    known_molecules: int
