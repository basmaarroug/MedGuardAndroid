"""NetworkX clinical knowledge graph for drug interactions, duplicates, and safety scoring."""

from __future__ import annotations

import json
import unicodedata
from collections import defaultdict
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

import networkx as nx

from app.nlp_extractor import convert_to_mg
from app.schemas import DetectedMedication, InteractionAlert, PatientProfile, SafetyLevel

DEFAULT_DATA_DIR = Path(__file__).resolve().parent.parent / "data"

SEVERITY_PENALTIES: Dict[str, int] = {
    "HIGH": 35,
    "MODERATE": 15,
    "LOW": 5,
}

SEVERITY_ORDER: Dict[str, int] = {"HIGH": 0, "MODERATE": 1, "LOW": 2}

PATIENT_NODE_ID = "PATIENT_PROFILE"

PREGNANCY_CONTRAINDICATED_CLASSES: Dict[str, str] = {
    "nsaid": "Risk of fetal kidney toxicity and premature closure of the ductus arteriosus.",
    "antiplatelet_nsaid": "At anti-inflammatory doses, risk of maternal and fetal bleeding and fetal heart or kidney toxicity.",
    "ace_inhibitor": "Contraindicated during pregnancy because of the risk of serious fetal kidney toxicity.",
    "anticoagulant_vka": "Major risk of birth defects and bleeding during pregnancy.",
    "anticoagulant_doac": "Contraindicated during pregnancy because safety data are limited and bleeding is a risk.",
    "statin": "Contraindicated during pregnancy because it may disrupt fetal cholesterol production.",
    "antibiotic_tetracycline": "Risk of tooth discoloration and bone abnormalities in the fetus.",
    "antibiotic_fluoroquinolone": "Potential risk of fetal cartilage damage; avoid during pregnancy.",
}

RENAL_CONTRAINDICATED_CLASSES: Dict[str, str] = {
    "nsaid": "NSAIDs reduce kidney perfusion and may cause severe acute kidney injury.",
    "antiplatelet_nsaid": "Risk of worsening kidney function and gastrointestinal bleeding in patients with kidney disease.",
    "antidiabetic_biguanide": "Risk of drug accumulation and severe lactic acidosis in patients with kidney disease.",
    "potassium_sparing_diuretic": "Risk of life-threatening hyperkalemia in patients with kidney disease.",
    "ace_inhibitor": "Closely monitor creatinine and blood potassium because of hyperkalemia and worsening kidney function risks.",
    "anticoagulant_doac": "Partial or substantial kidney elimination can lead to bleeding from drug accumulation unless the dose is adjusted.",
    "cardiac_glycoside": "Digoxin is primarily eliminated by the kidneys and has a narrow therapeutic range, creating a high risk of toxicity.",
}


def _norm_text(value: str) -> str:
    nfkd = unicodedata.normalize("NFKD", value.strip().lower())
    return "".join(ch for ch in nfkd if not unicodedata.combining(ch))


class MedicalKnowledgeGraph:
    """Undirected NetworkX graph modeling DDI severity, absorption spacing, and patient risks."""

    def __init__(self, data_dir: Path = DEFAULT_DATA_DIR) -> None:
        self.data_dir = Path(data_dir)
        self.graph: nx.Graph = nx.Graph()
        self.max_daily_doses: Dict[str, Dict[str, Any]] = {}
        self.molecules_meta: Dict[str, Dict[str, Any]] = {}
        self.alias_to_dci: Dict[str, str] = {}
        self._load_graph()

    def _load_graph(self) -> None:
        brands_path = self.data_dir / "brands_to_dci.json"
        doses_path = self.data_dir / "max_daily_doses.json"
        interactions_path = self.data_dir / "interactions.json"

        for required in (brands_path, doses_path, interactions_path):
            if not required.exists():
                raise FileNotFoundError(
                    f"Missing dataset file {required}. Run `python data/build_dataset.py`."
                )

        brands_payload = json.loads(brands_path.read_text(encoding="utf-8"))
        self.molecules_meta = brands_payload.get("molecules", {})
        raw_lookup = brands_payload.get("flat_lookup", {})
        self.alias_to_dci = {_norm_text(k): v for k, v in raw_lookup.items()}
        self.max_daily_doses = json.loads(doses_path.read_text(encoding="utf-8"))
        interactions = json.loads(interactions_path.read_text(encoding="utf-8"))

        for dci, meta in self.molecules_meta.items():
            self.graph.add_node(
                dci,
                display_name=meta.get("display_name", dci),
                drug_class=meta.get("drug_class", "unknown"),
                fasting_priority=bool(meta.get("fasting_priority", False)),
                evening_preferred=bool(meta.get("evening_preferred", False)),
                max_daily_mg=self.max_daily_doses.get(dci, {}).get("max_daily_mg"),
            )

        for edge in interactions:
            mol_a = edge["molecule_a"]
            mol_b = edge["molecule_b"]
            self.graph.add_edge(
                mol_a,
                mol_b,
                severity=edge["severity"],
                interaction_type=edge["interaction_type"],
                min_spacing_hours=float(edge.get("min_spacing_hours", 0.0)),
                description=edge["description"],
                recommendation=edge["recommendation"],
                source=edge.get("source", "Curated"),
            )

    def get_molecule_metadata(self, dci: str) -> Dict[str, Any]:
        """Return metadata for a canonical DCI if known."""
        if dci in self.graph.nodes:
            return dict(self.graph.nodes[dci])
        return self.molecules_meta.get(dci, {})

    def get_spacing_requirement(
        self, dci_a: str, dci_b: str
    ) -> Optional[Tuple[float, str, str]]:
        """Return (min_spacing_hours, description, recommendation) if two molecules require spacing."""
        if dci_a == dci_b or not self.graph.has_edge(dci_a, dci_b):
            return None
        attrs = self.graph.get_edge_data(dci_a, dci_b)
        spacing = float(attrs.get("min_spacing_hours", 0.0))
        if spacing <= 0:
            return None
        return spacing, attrs["description"], attrs["recommendation"]

    @staticmethod
    def enrich_medication_totals(medications: List[DetectedMedication]) -> List[DetectedMedication]:
        """Ensure dosage_mg and daily_total_mg are consistently populated (useful after manual edits)."""
        enriched: List[DetectedMedication] = []
        for med in medications:
            dosage_mg = med.dosage_mg
            if dosage_mg is None and med.dosage_value is not None and med.dosage_unit is not None:
                dosage_mg = convert_to_mg(med.dosage_value, med.dosage_unit)
            daily_total = med.daily_total_mg
            if dosage_mg is not None:
                daily_total = round(dosage_mg * med.frequency_per_day, 4)
            enriched.append(
                med.model_copy(
                    update={
                        "dosage_mg": dosage_mg,
                        "daily_total_mg": daily_total,
                    }
                )
            )
        return enriched

    def _check_allergy_match(
        self, allergy_raw: str, dci: str, drug_class: str, raw_names: List[str]
    ) -> Optional[Tuple[str, str]]:
        """Return (title_suffix, clinical_explanation) if `allergy_raw` matches this medication."""
        norm_allergy = _norm_text(allergy_raw)
        if not norm_allergy:
            return None

        norm_dci = _norm_text(dci.replace("_", " "))
        norm_display = _norm_text(self.get_molecule_metadata(dci).get("display_name", dci))

        # 1. Penicillin allergy -> penicillin antibiotics
        if any(k in norm_allergy for k in ("penicill", "beta-lact", "betalact")):
            if drug_class == "antibiotic_penicillin" or dci == "amoxicillin":
                return (
                    f"Penicillin allergy: {norm_display}",
                    "Major contraindication: this medicine is a penicillin and may cause a severe allergic reaction, "
                    "including hives, swelling, or anaphylactic shock.",
                )

        # 2. Aspirin allergy -> aspirin + NSAID cross-reactivity
        if any(k in norm_allergy for k in ("aspirin", "salicyl", "kardegic", "aspegic")):
            if dci == "acetylsalicylic_acid":
                return (
                    f"Aspirin allergy: {norm_display}",
                    "This medicine contains acetylsalicylic acid (aspirin), which is listed as an allergy.",
                )
            if drug_class == "nsaid":
                return (
                    f"Aspirin allergy / NSAID cross-reactivity: {norm_display}",
                    "Aspirin and NSAIDs may cause cross-allergic reactions, including bronchospasm and swelling.",
                )

        # 3. NSAID (AINS) allergy -> NSAIDs and aspirin
        if any(k in norm_allergy for k in ("ains", "nsaid", "anti-inflammatoire", "antiinflammatoire")):
            if drug_class in {"nsaid", "antiplatelet_nsaid"}:
                return (
                    f"NSAID allergy: {norm_display}",
                    "This medicine is a nonsteroidal anti-inflammatory drug (NSAID) and is contraindicated based on your profile.",
                )

        # 4. Direct match against canonical DCI, brand alias, or raw name
        mapped_dci = self.alias_to_dci.get(norm_allergy)
        if mapped_dci == dci or norm_allergy in norm_dci or norm_allergy in norm_display:
            return (
                f"Allergy match: {norm_display}",
                "This medicine matches an allergy in your profile.",
            )

        for raw in raw_names:
            norm_raw = _norm_text(raw)
            if norm_allergy in norm_raw or (len(norm_raw) >= 4 and norm_raw in norm_allergy):
                return (
                    f"Allergy match: {norm_display}",
                    "This medicine matches an allergy in your profile.",
                )

        return None

    def _evaluate_patient_profile(
        self,
        eval_graph: nx.Graph,
        by_dci: Dict[str, List[DetectedMedication]],
        patient_profile: PatientProfile,
    ) -> List[InteractionAlert]:
        """Inject a dynamic PATIENT_PROFILE node into `eval_graph` and detect contraindications."""
        profile_alerts: List[InteractionAlert] = []
        eval_graph.add_node(
            PATIENT_NODE_ID,
            node_type="patient_profile",
            allergies=list(patient_profile.allergies),
            is_pregnant=patient_profile.is_pregnant,
            renal_insufficiency=patient_profile.renal_insufficiency,
        )

        for dci, group in sorted(by_dci.items()):
            meta = self.get_molecule_metadata(dci)
            display = meta.get("display_name", dci.replace("_", " ").title())
            drug_class = str(meta.get("drug_class", "unknown"))
            raw_names = [m.raw_name for m in group]

            # 1. Allergies
            seen_allergy_titles: set[str] = set()
            for allergy in patient_profile.allergies:
                match = self._check_allergy_match(allergy, dci, drug_class, raw_names)
                if match is None:
                    continue
                title, explanation = match
                if title in seen_allergy_titles:
                    continue
                seen_allergy_titles.add(title)
                eval_graph.add_edge(
                    PATIENT_NODE_ID,
                    dci,
                    severity="HIGH",
                    interaction_type="ALLERGY",
                )
                profile_alerts.append(
                    InteractionAlert(
                        severity="HIGH",
                        interaction_type="ALLERGY",
                        medications_involved=[dci],
                        raw_names_involved=raw_names,
                        title=title,
                        description=explanation,
                        recommendation=(
                            "Do not take this medicine. Contact your doctor or pharmacist immediately for a safe alternative."
                        ),
                    )
                )

            # 2. Pregnancy contraindications
            if patient_profile.is_pregnant and drug_class in PREGNANCY_CONTRAINDICATED_CLASSES:
                eval_graph.add_edge(
                    PATIENT_NODE_ID,
                    dci,
                    severity="HIGH",
                    interaction_type="PATIENT_CONTRAINDICATION",
                )
                profile_alerts.append(
                    InteractionAlert(
                        severity="HIGH",
                        interaction_type="PATIENT_CONTRAINDICATION",
                        medications_involved=[dci],
                        raw_names_involved=raw_names,
                        title=f"Pregnancy contraindication: {display}",
                        description=PREGNANCY_CONTRAINDICATED_CLASSES[drug_class],
                        recommendation=(
                            "Avoid this treatment during pregnancy and seek prompt medical advice."
                        ),
                    )
                )

            # 3. Renal insufficiency contraindications
            if patient_profile.renal_insufficiency and drug_class in RENAL_CONTRAINDICATED_CLASSES:
                eval_graph.add_edge(
                    PATIENT_NODE_ID,
                    dci,
                    severity="HIGH",
                    interaction_type="PATIENT_CONTRAINDICATION",
                )
                profile_alerts.append(
                    InteractionAlert(
                        severity="HIGH",
                        interaction_type="PATIENT_CONTRAINDICATION",
                        medications_involved=[dci],
                        raw_names_involved=raw_names,
                        title=f"Kidney disease contraindication: {display}",
                        description=RENAL_CONTRAINDICATED_CLASSES[drug_class],
                        recommendation=(
                            "Do not start or adjust this medicine without approval from your kidney specialist or clinician."
                        ),
                    )
                )

        return profile_alerts

    def evaluate(
        self,
        medications: List[DetectedMedication],
        patient_profile: Optional[PatientProfile] = None,
    ) -> Tuple[List[InteractionAlert], int, SafetyLevel, str]:
        """Run duplicate, overdose, DDI, and dynamic PATIENT_PROFILE contraindication checks."""
        eval_graph = self.graph.copy()
        alerts: List[InteractionAlert] = []

        # Group medications by canonical DCI
        by_dci: Dict[str, List[DetectedMedication]] = defaultdict(list)
        for med in medications:
            by_dci[med.canonical_dci].append(med)

        # 1. Dynamic PATIENT_PROFILE node & allergy/physiological contraindications
        if patient_profile is not None and (
            patient_profile.allergies
            or patient_profile.is_pregnant
            or patient_profile.renal_insufficiency
        ):
            alerts.extend(self._evaluate_patient_profile(eval_graph, by_dci, patient_profile))

        # 2. Duplicate active-ingredient & cumulative overdose detection
        for dci, group in by_dci.items():
            display = self.get_molecule_metadata(dci).get("display_name", dci.title())
            raw_names = [m.raw_name for m in group]

            if len(group) >= 2:
                alerts.append(
                    InteractionAlert(
                        severity="MODERATE",
                        interaction_type="DUPLICATE",
                        medications_involved=[dci],
                        raw_names_involved=raw_names,
                        title=f"Duplicate active ingredient: {display}",
                        description=(
                            f"Multiple medicines containing {display} were detected; "
                            f"this increases the risk of cumulative overdose."
                        ),
                        recommendation=(
                            "Ask your pharmacist or doctor whether these medicines are duplicates before taking them together."
                        ),
                    )
                )

            dose_rule = self.max_daily_doses.get(dci)
            known_totals = [m.daily_total_mg for m in group if m.daily_total_mg is not None]
            if dose_rule and known_totals:
                cumulative_mg = round(sum(known_totals), 2)
                max_mg = float(dose_rule["max_daily_mg"])
                warn_ratio = float(dose_rule.get("warning_ratio", 0.8))

                if cumulative_mg > max_mg:
                    alerts.append(
                        InteractionAlert(
                            severity="HIGH",
                            interaction_type="OVERDOSE",
                            medications_involved=[dci],
                            raw_names_involved=raw_names,
                            title=f"Cumulative overdose detected: {display} ({cumulative_mg:g} mg/day)",
                            description=(
                                f"The estimated total dose of {display} is {cumulative_mg:g} mg/day, "
                                f"which exceeds the recommended maximum of {max_mg:g} mg/day. "
                                f"{dose_rule.get('clinical_note', '')}"
                            ).strip(),
                            recommendation=(
                                "Do not take these combined doses. Contact your doctor or pharmacist immediately to adjust the dose."
                            ),
                        )
                    )
                elif cumulative_mg >= max_mg * warn_ratio:
                    alerts.append(
                        InteractionAlert(
                            severity="MODERATE",
                            interaction_type="OVERDOSE",
                            medications_involved=[dci],
                            raw_names_involved=raw_names,
                            title=f"High dose near the maximum: {display} ({cumulative_mg:g} mg/day)",
                            description=(
                                f"The estimated daily dose ({cumulative_mg:g} mg/day) is near the "
                                f"maximum of {max_mg:g} mg/day. {dose_rule.get('clinical_note', '')}"
                            ).strip(),
                            recommendation="Follow the prescribed intervals between doses.",
                        )
                    )

        # 3. Pairwise drug-drug interactions from NetworkX graph
        unique_dcis = sorted(by_dci.keys())
        for i in range(len(unique_dcis)):
            for j in range(i + 1, len(unique_dcis)):
                dci_a = unique_dcis[i]
                dci_b = unique_dcis[j]
                if not eval_graph.has_edge(dci_a, dci_b):
                    continue

                edge = eval_graph.get_edge_data(dci_a, dci_b)
                disp_a = self.get_molecule_metadata(dci_a).get("display_name", dci_a)
                disp_b = self.get_molecule_metadata(dci_b).get("display_name", dci_b)
                raw_involved = [m.raw_name for m in by_dci[dci_a] + by_dci[dci_b]]

                spacing = float(edge.get("min_spacing_hours", 0.0))
                alerts.append(
                    InteractionAlert(
                        severity=edge["severity"],
                        interaction_type=edge["interaction_type"],
                        medications_involved=[dci_a, dci_b],
                        raw_names_involved=raw_involved,
                        title=f"Interaction {disp_a} + {disp_b}",
                        description=edge["description"],
                        recommendation=edge["recommendation"],
                        min_spacing_hours=spacing if spacing > 0 else None,
                    )
                )

        # Sort alerts by clinical severity
        alerts.sort(key=lambda a: (SEVERITY_ORDER.get(a.severity, 9), a.title))

        # 4. Compute safety score (0 - 100)
        penalty = sum(SEVERITY_PENALTIES.get(a.severity, 0) for a in alerts)
        safety_score = max(0, min(100, 100 - penalty))

        if safety_score >= 80:
            safety_level: SafetyLevel = "SAFE"
        elif safety_score >= 50:
            safety_level = "CAUTION"
        else:
            safety_level = "DANGER"

        summary = self._build_summary(medications, alerts, safety_score, safety_level)
        return alerts, safety_score, safety_level, summary

    def analyze(
        self,
        medications: List[DetectedMedication],
        patient_profile: Optional[PatientProfile] = None,
    ) -> Tuple[List[InteractionAlert], int, SafetyLevel, str]:
        """Backward-compatible alias for evaluate()."""
        return self.evaluate(medications, patient_profile=patient_profile)

    @staticmethod
    def _build_summary(
        medications: List[DetectedMedication],
        alerts: List[InteractionAlert],
        safety_score: int,
        safety_level: SafetyLevel,
    ) -> str:
        if not medications:
            return "No medication could be identified in the provided images."

        high_count = sum(1 for a in alerts if a.severity == "HIGH")
        mod_count = sum(1 for a in alerts if a.severity == "MODERATE")
        low_count = sum(1 for a in alerts if a.severity == "LOW")

        if not alerts:
            return (
                f"{len(medications)} medication(s) analyzed. No dangerous interactions "
                f"or overdose detected (safety score: {safety_score}/100)."
            )

        return (
            f"{len(medications)} medication(s) analyzed — {safety_level} level "
            f"(score: {safety_score}/100): {high_count} critical alert(s), "
            f"{mod_count} moderate, {low_count} low-severity."
        )
