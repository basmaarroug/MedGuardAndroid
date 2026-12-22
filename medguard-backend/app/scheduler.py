"""SmartMedicationScheduler: resolves absorption conflicts and builds daily intake schedules."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Dict, List, Optional, Tuple

from app.knowledge_graph import MedicalKnowledgeGraph
from app.schemas import DetectedMedication, MedicationScheduleItem

DEFAULT_MOMENT_TIMES: Dict[str, str] = {
    "morning": "08:00",
    "midday": "13:00",
    "evening": "20:00",
    "bedtime": "22:00",
}

DEFAULT_SLOTS_BY_FREQ: Dict[int, List[str]] = {
    1: ["08:00"],
    2: ["08:00", "20:00"],
    3: ["08:00", "13:00", "20:00"],
    4: ["08:00", "12:00", "16:00", "20:00"],
}

MIN_DAY_MINUTES = 6 * 60 + 30   # 06:30
MAX_DAY_MINUTES = 22 * 60 + 30  # 22:30


def _to_minutes(hhmm: str) -> int:
    hours, mins = hhmm.split(":")
    return int(hours) * 60 + int(mins)


def _to_hhmm(minutes: int) -> str:
    minutes = max(0, min(23 * 60 + 59, minutes))
    return f"{minutes // 60:02d}:{minutes % 60:02d}"


def _format_dosage(med: DetectedMedication) -> str:
    if med.dosage_value is not None and med.dosage_unit is not None:
        val_str = f"{med.dosage_value:g}"
        return f"{val_str} {med.dosage_unit}"
    return "Dosage not specified"


@dataclass
class _ScheduleSlot:
    med: DetectedMedication
    original_min: int
    current_min: int
    was_shifted: bool = False
    shift_reasons: Optional[List[str]] = None

    def __post_init__(self) -> None:
        if self.shift_reasons is None:
            self.shift_reasons = []


class SmartMedicationScheduler:
    """Generates conflict-free daily medication schedules respecting absorption spacing."""

    def __init__(self, knowledge_graph: MedicalKnowledgeGraph) -> None:
        self.kg = knowledge_graph

    def _default_times_for_medication(self, med: DetectedMedication) -> List[str]:
        """Determine baseline HH:MM slots from extracted moments or frequency."""
        if med.moments:
            times = [DEFAULT_MOMENT_TIMES[m] for m in med.moments if m in DEFAULT_MOMENT_TIMES]
            if len(times) == med.frequency_per_day:
                return times
            if times and med.frequency_per_day <= len(times):
                return times[: med.frequency_per_day]

        meta = self.kg.get_molecule_metadata(med.canonical_dci)
        if med.frequency_per_day == 1 and meta.get("evening_preferred"):
            return ["20:00"]

        if med.frequency_per_day in DEFAULT_SLOTS_BY_FREQ:
            return list(DEFAULT_SLOTS_BY_FREQ[med.frequency_per_day])

        # Evenly space >= 5 doses across waking hours (07:00 - 22:00)
        count = max(1, med.frequency_per_day)
        start = 7 * 60
        end = 22 * 60
        step = (end - start) // max(1, count - 1)
        return [_to_hhmm(start + i * step) for i in range(count)]

    def _anchor_priority(self, dci: str) -> Tuple[int, str]:
        """Lower tuple value = higher priority to stay anchored (less likely to be shifted)."""
        meta = self.kg.get_molecule_metadata(dci)
        if meta.get("fasting_priority"):
            return (0, dci)
        drug_class = str(meta.get("drug_class", ""))
        if drug_class.startswith("antibiotic"):
            return (1, dci)
        if drug_class.startswith("mineral_"):
            return (3, dci)
        return (2, dci)

    def _build_instruction(self, med: DetectedMedication) -> Optional[str]:
        meta = self.kg.get_molecule_metadata(med.canonical_dci)
        drug_class = str(meta.get("drug_class", ""))
        if meta.get("fasting_priority"):
            return "Take on an empty stomach with a full glass of water (30 minutes before a meal)."
        if drug_class in {"nsaid", "antidiabetic_biguanide", "corticosteroid"}:
            return "Preferably take with a meal to protect the stomach."
        if meta.get("evening_preferred"):
            return "Take in the evening for best overnight effect."
        return None

    def _is_slot_valid(
        self,
        candidate_min: int,
        slot_index: int,
        slots: List[_ScheduleSlot],
    ) -> bool:
        """Check whether placing slots[slot_index] at candidate_min satisfies all spacing rules."""
        if candidate_min < MIN_DAY_MINUTES or candidate_min > MAX_DAY_MINUTES:
            return False

        target_dci = slots[slot_index].med.canonical_dci
        for idx, other in enumerate(slots):
            if idx == slot_index:
                continue
            # Keep same medication's multiple daily doses reasonably separated (>= 3h)
            if other.med.canonical_dci == target_dci:
                if abs(candidate_min - other.current_min) < 180:
                    return False
                continue

            req = self.kg.get_spacing_requirement(target_dci, other.med.canonical_dci)
            if req is not None:
                min_hours, _, _ = req
                if abs(candidate_min - other.current_min) < int(round(min_hours * 60)):
                    return False
        return True

    def generate_schedule(
        self, medications: List[DetectedMedication]
    ) -> List[MedicationScheduleItem]:
        """Assign default slots and automatically shift conflicting intakes with explanations."""
        if not medications:
            return []

        slots: List[_ScheduleSlot] = []
        for med in medications:
            for hhmm in self._default_times_for_medication(med):
                mins = _to_minutes(hhmm)
                slots.append(_ScheduleSlot(med=med, original_min=mins, current_min=mins))

        # Iteratively resolve spacing conflicts until stable or max passes reached
        for _ in range(len(slots) * 3 + 2):
            changed = False
            for i in range(len(slots)):
                for j in range(i + 1, len(slots)):
                    slot_a = slots[i]
                    slot_b = slots[j]
                    req = self.kg.get_spacing_requirement(
                        slot_a.med.canonical_dci, slot_b.med.canonical_dci
                    )
                    if req is None:
                        continue

                    min_hours, _, _ = req
                    min_gap = int(round(min_hours * 60))
                    if abs(slot_a.current_min - slot_b.current_min) >= min_gap:
                        continue

                    # Decide which slot stays anchored and which shifts
                    prio_a = self._anchor_priority(slot_a.med.canonical_dci)
                    prio_b = self._anchor_priority(slot_b.med.canonical_dci)
                    if prio_a <= prio_b:
                        anchor_idx, shift_idx = i, j
                    else:
                        anchor_idx, shift_idx = j, i

                    anchor = slots[anchor_idx]
                    shifter = slots[shift_idx]

                    # Build candidate times ordered by minimal disruption
                    candidates: List[int] = [
                        anchor.current_min + min_gap,
                        anchor.current_min - min_gap,
                    ]
                    for offset in range(30, 14 * 60, 30):
                        candidates.append(anchor.current_min + min_gap + offset)
                        candidates.append(anchor.current_min - min_gap - offset)

                    chosen_min: Optional[int] = None
                    for cand in candidates:
                        if self._is_slot_valid(cand, shift_idx, slots):
                            chosen_min = cand
                            break

                    if chosen_min is not None and chosen_min != shifter.current_min:
                        old_hhmm = _to_hhmm(shifter.original_min)
                        new_hhmm = _to_hhmm(chosen_min)
                        anchor_disp = self.kg.get_molecule_metadata(
                            anchor.med.canonical_dci
                        ).get("display_name", anchor.med.raw_name)

                        shifter.current_min = chosen_min
                        shifter.was_shifted = chosen_min != shifter.original_min
                        reason = (
                            f"Moved from {old_hhmm} to {new_hhmm} to maintain at least "
                            f"{min_hours:g} hours between doses of {anchor_disp} and reduce "
                            "the risk of decreased absorption."
                        )
                        if shifter.shift_reasons is not None and reason not in shifter.shift_reasons:
                            shifter.shift_reasons.append(reason)
                        changed = True
            if not changed:
                break

        schedule_items: List[MedicationScheduleItem] = []
        for slot in slots:
            med = slot.med
            med_label = med.display_name or med.raw_name
            schedule_items.append(
                MedicationScheduleItem(
                    medication_id=med.id,
                    medication_name=med_label,
                    canonical_dci=med.canonical_dci,
                    dosage=_format_dosage(med),
                    scheduled_time=_to_hhmm(slot.current_min),
                    original_time=_to_hhmm(slot.original_min),
                    was_shifted=slot.was_shifted,
                    shift_reason=" ".join(slot.shift_reasons) if slot.shift_reasons else None,
                    instructions=self._build_instruction(med),
                )
            )

        schedule_items.sort(key=lambda item: (item.scheduled_time, item.medication_name.lower()))
        return schedule_items
