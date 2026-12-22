"""Autonomous dataset builder for MedGuard AI.

Fetches drug-interaction metadata from the OpenFDA Drug Label API and merges it
with a curated French/international clinical dataset covering:
1. Brand/synonym -> canonical DCI mappings (`brands_to_dci.json`)
2. Drug-drug interactions & absorption spacing rules (`interactions.json`)
3. Maximum daily doses per molecule (`max_daily_doses.json`)

Usage:
    python data/build_dataset.py            # Query OpenFDA + merge curated rules
    python data/build_dataset.py --offline  # Build immediately from curated rules
"""

from __future__ import annotations

import argparse
import json
import logging
import re
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

import requests

logging.basicConfig(level=logging.INFO, format="[%(levelname)s] %(message)s")
logger = logging.getLogger("medguard.dataset")

DATA_DIR = Path(__file__).resolve().parent
OPENFDA_ENDPOINT = "https://api.fda.gov/drug/label.json"

# Canonical DCI -> metadata + known commercial brands (FR + International)
CURATED_BRANDS_TO_DCI: Dict[str, Dict[str, Any]] = {
    "paracetamol": {
        "display_name": "Paracétamol",
        "drug_class": "analgesic_antipyretic",
        "brands": [
            "doliprane", "efferalgan", "dafalgan", "tylenol", "panadol",
            "paracetamol", "acetaminophen", "paracétamol", "dolko", "claradol",
        ],
    },
    "ibuprofen": {
        "display_name": "Ibuprofène",
        "drug_class": "nsaid",
        "brands": [
            "advil", "nurofen", "spifen", "ibuprofene", "ibuprofen",
            "ibuprofène", "antarène", "antarene", "motrin", "brufen",
        ],
    },
    "ketoprofen": {
        "display_name": "Kétoprofène",
        "drug_class": "nsaid",
        "brands": ["profenid", "ketum", "ketoprofene", "kétoprofène", "ketoprofen"],
    },
    "diclofenac": {
        "display_name": "Diclofénac",
        "drug_class": "nsaid",
        "brands": ["voltarene", "voltarène", "diclofenac", "diclofénac", "flector"],
    },
    "acetylsalicylic_acid": {
        "display_name": "Acide acétylsalicylique (Aspirine)",
        "drug_class": "antiplatelet_nsaid",
        "brands": [
            "kardegic", "kardégic", "aspegic", "aspégic", "aspirine",
            "aspirin", "acide acetylsalicylique", "acide acétylsalicylique",
        ],
    },
    "warfarin": {
        "display_name": "Warfarine",
        "drug_class": "anticoagulant_vka",
        "brands": ["coumadine", "coumadin", "warfarine", "warfarin"],
    },
    "fluindione": {
        "display_name": "Fluindione",
        "drug_class": "anticoagulant_vka",
        "brands": ["previscan", "préviscan", "fluindione"],
    },
    "apixaban": {
        "display_name": "Apixaban",
        "drug_class": "anticoagulant_doac",
        "brands": ["eliquis", "apixaban"],
    },
    "rivaroxaban": {
        "display_name": "Rivaroxaban",
        "drug_class": "anticoagulant_doac",
        "brands": ["xarelto", "rivaroxaban"],
    },
    "clopidogrel": {
        "display_name": "Clopidogrel",
        "drug_class": "antiplatelet",
        "brands": ["plavix", "clopidogrel"],
    },
    "levothyroxine": {
        "display_name": "Lévothyroxine",
        "drug_class": "thyroid_hormone",
        "fasting_priority": True,
        "brands": [
            "levothyrox", "lévothyrox", "l-thyroxine", "euthyrox",
            "synthroid", "levothyroxine", "lévothyroxine", "thyrofix",
        ],
    },
    "ferrous_sulfate": {
        "display_name": "Fer (Sulfate ferreux)",
        "drug_class": "mineral_iron",
        "brands": [
            "tardyferon", "tardyféron", "ferograd", "timofral", "fero-grad",
            "ferrous sulfate", "sulfate ferreux", "fer", "iron", "fumafer",
        ],
    },
    "calcium": {
        "display_name": "Calcium",
        "drug_class": "mineral_calcium",
        "brands": [
            "cacit", "caltrate", "orocal", "calperos", "ideos", "idéos",
            "calcium", "carbonate de calcium", "calcium carbonate",
        ],
    },
    "magnesium": {
        "display_name": "Magnésium",
        "drug_class": "mineral_magnesium",
        "brands": ["magne b6", "magné b6", "megamag", "magnesium", "magnésium"],
    },
    "ciprofloxacin": {
        "display_name": "Ciprofloxacine",
        "drug_class": "antibiotic_fluoroquinolone",
        "brands": ["ciflox", "cipro", "ciprofloxacine", "ciprofloxacin"],
    },
    "amoxicillin": {
        "display_name": "Amoxicilline",
        "drug_class": "antibiotic_penicillin",
        "brands": [
            "clamoxyl", "augmentin", "amoxicilline", "amoxicillin", "amoxil",
        ],
    },
    "azithromycin": {
        "display_name": "Azithromycine",
        "drug_class": "antibiotic_macrolide",
        "brands": ["zithromax", "azithromycine", "azithromycin"],
    },
    "doxycycline": {
        "display_name": "Doxycycline",
        "drug_class": "antibiotic_tetracycline",
        "brands": ["doxycycline", "tolexine", "doxypalu", "vibramycin"],
    },
    "metformin": {
        "display_name": "Metformine",
        "drug_class": "antidiabetic_biguanide",
        "brands": ["glucophage", "stagid", "metformine", "metformin", "eucreas"],
    },
    "omeprazole": {
        "display_name": "Oméprazole",
        "drug_class": "ppi",
        "fasting_priority": True,
        "brands": [
            "mopral", "zoltum", "prilosec", "omeprazole", "oméprazole",
            "inexium", "esomeprazole", "ésoméprazole",
        ],
    },
    "simvastatin": {
        "display_name": "Simvastatine",
        "drug_class": "statin",
        "evening_preferred": True,
        "brands": ["zocor", "lodales", "simvastatine", "simvastatin"],
    },
    "atorvastatin": {
        "display_name": "Atorvastatine",
        "drug_class": "statin",
        "brands": ["tahor", "lipitor", "atorvastatine", "atorvastatin"],
    },
    "ramipril": {
        "display_name": "Ramipril",
        "drug_class": "ace_inhibitor",
        "brands": ["triatec", "ramipril", "altace"],
    },
    "lisinopril": {
        "display_name": "Lisinopril",
        "drug_class": "ace_inhibitor",
        "brands": ["zestril", "prinivil", "lisinopril"],
    },
    "furosemide": {
        "display_name": "Furosémide",
        "drug_class": "loop_diuretic",
        "brands": ["lasilix", "lasix", "furosemide", "furosémide"],
    },
    "spironolactone": {
        "display_name": "Spironolactone",
        "drug_class": "potassium_sparing_diuretic",
        "brands": ["aldactone", "spironolactone"],
    },
    "tramadol": {
        "display_name": "Tramadol",
        "drug_class": "opioid_analgesic",
        "brands": ["topalgic", "contramal", "ixprim", "zaldiar", "tramadol", "ultram"],
    },
    "fluoxetine": {
        "display_name": "Fluoxétine",
        "drug_class": "ssri",
        "brands": ["prozac", "fluoxetine", "fluoxétine"],
    },
    "digoxin": {
        "display_name": "Digoxine",
        "drug_class": "cardiac_glycoside",
        "brands": ["digoxine", "digoxin", "lanoxin", "hemigoxine"],
    },
    "prednisone": {
        "display_name": "Prednisone",
        "drug_class": "corticosteroid",
        "brands": ["cortancyl", "prednisone", "solupred", "prednisolone"],
    },
    "alendronate": {
        "display_name": "Alendronate",
        "drug_class": "bisphosphonate",
        "fasting_priority": True,
        "brands": ["fosamax", "alendronate", "acide alendronique"],
    },
}

# Max daily doses in milligrams (mg)
CURATED_MAX_DAILY_DOSES: Dict[str, Dict[str, Any]] = {
    "paracetamol": {
        "max_daily_mg": 4000.0,
        "warning_ratio": 0.75,
        "clinical_note": "Risque d'hépatotoxicité sévère au-delà de 4 000 mg/jour chez l'adulte (3 000 mg chez les sujets fragiles).",
    },
    "ibuprofen": {
        "max_daily_mg": 2400.0,
        "warning_ratio": 0.5,
        "clinical_note": "Dose maximale sous prescription : 2 400 mg/jour (1 200 mg/j en automédication). Risque digestif et rénal.",
    },
    "ketoprofen": {
        "max_daily_mg": 200.0,
        "warning_ratio": 0.8,
        "clinical_note": "Ne pas dépasser 200 mg/jour (risque d'hémorragie digestive et d'insuffisance rénale).",
    },
    "diclofenac": {
        "max_daily_mg": 150.0,
        "warning_ratio": 0.8,
        "clinical_note": "Dose maximale orale de 150 mg/jour.",
    },
    "acetylsalicylic_acid": {
        "max_daily_mg": 3000.0,
        "warning_ratio": 0.8,
        "clinical_note": "Dose antiagrégante usuelle : 75-300 mg/j ; seuil antalgique maximal : 3 000 mg/jour.",
    },
    "tramadol": {
        "max_daily_mg": 400.0,
        "warning_ratio": 0.75,
        "clinical_note": "Ne pas dépasser 400 mg/jour (risque de dépression respiratoire et de convulsions).",
    },
    "metformin": {
        "max_daily_mg": 3000.0,
        "warning_ratio": 0.85,
        "clinical_note": "Dose maximale quotidienne de 3 000 mg/jour répartie aux repas.",
    },
    "amoxicillin": {
        "max_daily_mg": 3000.0,
        "warning_ratio": 0.85,
        "clinical_note": "Dose adulte usuelle maximale : 3 g/jour (hors infections sévères spécifiques).",
    },
    "ciprofloxacin": {
        "max_daily_mg": 1500.0,
        "warning_ratio": 0.85,
        "clinical_note": "Dose maximale orale : 1 500 mg/jour.",
    },
    "omeprazole": {
        "max_daily_mg": 40.0,
        "warning_ratio": 0.9,
        "clinical_note": "Dose standard maximale : 40 mg/jour.",
    },
    "simvastatin": {
        "max_daily_mg": 80.0,
        "warning_ratio": 0.75,
        "clinical_note": "La dose de 80 mg/jour expose à un risque accru de rhabdomyolyse.",
    },
    "atorvastatin": {
        "max_daily_mg": 80.0,
        "warning_ratio": 0.85,
        "clinical_note": "Dose maximale : 80 mg/jour.",
    },
    "ramipril": {
        "max_daily_mg": 10.0,
        "warning_ratio": 0.9,
        "clinical_note": "Dose maximale usuelle : 10 mg/jour.",
    },
    "levothyroxine": {
        "max_daily_mg": 0.3,
        "warning_ratio": 0.8,
        "clinical_note": "Posologie exprimée en microgrammes (µg) ; dépassement rare au-delà de 300 µg/jour.",
    },
    "warfarin": {
        "max_daily_mg": 15.0,
        "warning_ratio": 0.7,
        "clinical_note": "Marge thérapeutique étroite ; ajustement strict selon l'INR.",
    },
    "furosemide": {
        "max_daily_mg": 600.0,
        "warning_ratio": 0.8,
        "clinical_note": "Surveillance ionogramme et fonction rénale requise.",
    },
    "ferrous_sulfate": {
        "max_daily_mg": 240.0,
        "warning_ratio": 0.85,
        "clinical_note": "En fer-élément, la dose adulte dépasse rarement 200-240 mg/jour.",
    },
}

# Curated clinically validated interactions + absorption spacing rules
CURATED_INTERACTIONS: List[Dict[str, Any]] = [
    # --- Absorption / Chelation spacing rules (SmartMedicationScheduler) ---
    {
        "molecule_a": "levothyroxine",
        "molecule_b": "ferrous_sulfate",
        "severity": "MODERATE",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 4.0,
        "description": "Le fer forme des complexes insolubles avec la lévothyroxine dans le tube digestif, réduisant fortement son absorption et son efficacité thyroïdienne.",
        "recommendation": "Espacer la prise de Lévothyroxine et de Fer d'au moins 4 heures (Lévothyroxine le matin à jeun, Fer au déjeuner ou au dîner).",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "levothyroxine",
        "molecule_b": "calcium",
        "severity": "MODERATE",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 4.0,
        "description": "Le calcium diminue l'absorption intestinale de la lévothyroxine par chélation.",
        "recommendation": "Espacer d'au moins 4 heures entre la Lévothyroxine (à jeun) et le Calcium.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "levothyroxine",
        "molecule_b": "magnesium",
        "severity": "LOW",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 4.0,
        "description": "Les sels de magnésium peuvent réduire l'absorption digestive de la lévothyroxine.",
        "recommendation": "Respecter un intervalle de 4 heures entre les deux prises.",
        "source": "Curated Clinical Guidelines",
    },
    {
        "molecule_a": "levothyroxine",
        "molecule_b": "omeprazole",
        "severity": "LOW",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 4.0,
        "description": "L'augmentation du pH gastrique par l'oméprazole peut diminuer la dissolution et l'absorption de la lévothyroxine.",
        "recommendation": "Prendre la lévothyroxine à jeun le matin et décaler l'oméprazole d'au moins 4 heures si possible.",
        "source": "Curated Clinical Guidelines",
    },
    {
        "molecule_a": "ciprofloxacin",
        "molecule_b": "ferrous_sulfate",
        "severity": "HIGH",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 4.0,
        "description": "Le fer chélate la ciprofloxacine et peut réduire son absorption jusqu'à 50-90%, exposant à un échec thérapeutique antibiotique.",
        "recommendation": "Espacer impérativement d'au moins 4 heures (ou prendre l'antibiotique 2h avant ou 4h après le fer).",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "ciprofloxacin",
        "molecule_b": "calcium",
        "severity": "MODERATE",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 3.0,
        "description": "Le calcium diminue significativement l'absorption des fluoroquinolones par chélation.",
        "recommendation": "Espacer la ciprofloxacine et le calcium d'au moins 3 à 4 heures.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "ciprofloxacin",
        "molecule_b": "magnesium",
        "severity": "MODERATE",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 3.0,
        "description": "Le magnésium réduit l'absorption digestive de la ciprofloxacine.",
        "recommendation": "Espacer les prises d'au moins 3 heures.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "doxycycline",
        "molecule_b": "ferrous_sulfate",
        "severity": "MODERATE",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 3.0,
        "description": "Le fer réduit l'absorption intestinale de la doxycycline.",
        "recommendation": "Espacer les deux prises d'au moins 3 heures.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "doxycycline",
        "molecule_b": "calcium",
        "severity": "MODERATE",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 2.0,
        "description": "Le calcium diminue l'absorption digestive des tétracyclines.",
        "recommendation": "Espacer la doxycycline et le calcium d'au moins 2 heures.",
        "source": "Curated Clinical Guidelines",
    },
    {
        "molecule_a": "alendronate",
        "molecule_b": "calcium",
        "severity": "MODERATE",
        "interaction_type": "ABSORPTION",
        "min_spacing_hours": 2.0,
        "description": "Le calcium bloque presque totalement l'absorption de l'alendronate s'ils sont pris ensemble.",
        "recommendation": "Prendre l'alendronate strictement à jeun avec un grand verre d'eau et attendre au moins 2 heures avant le calcium.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    # --- High-risk Pharmacodynamic / Metabolic interactions ---
    {
        "molecule_a": "warfarin",
        "molecule_b": "ibuprofen",
        "severity": "HIGH",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Association contre-indiquée/déconseillée : majoration majeure du risque hémorragique (digestif et systémique) par irritation gastrique et inhibition plaquettaire.",
        "recommendation": "Éviter l'ibuprofène sous warfarine ; consulter un médecin pour un antalgique alternatif (ex. paracétamol à dose contrôlée).",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "warfarin",
        "molecule_b": "acetylsalicylic_acid",
        "severity": "HIGH",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Risque hémorragique sévère par synergie entre anticoagulant AVK et antiagrégant/AINS.",
        "recommendation": "Association à haut risque nécessitant une validation médicale stricte et une surveillance rapprochée de l'INR.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "warfarin",
        "molecule_b": "ketoprofen",
        "severity": "HIGH",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Risque très élevé d'hémorragie digestive grave sous AVK + AINS.",
        "recommendation": "Ne pas associer sans avis médical urgent.",
        "source": "Curated Clinical Guidelines",
    },
    {
        "molecule_a": "warfarin",
        "molecule_b": "diclofenac",
        "severity": "HIGH",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Risque hémorragique majeur par association AVK et diclofénac.",
        "recommendation": "Contre-indication relative ; demander un avis médical immédiat.",
        "source": "Curated Clinical Guidelines",
    },
    {
        "molecule_a": "fluindione",
        "molecule_b": "ibuprofen",
        "severity": "HIGH",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Risque majeur d'hémorragie digestive et de déséquilibre de l'INR (Préviscan + AINS).",
        "recommendation": "Éviter les AINS ; contacter le médecin prescripteur.",
        "source": "Curated Clinical Guidelines",
    },
    {
        "molecule_a": "apixaban",
        "molecule_b": "ibuprofen",
        "severity": "HIGH",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Majoration significative du risque de saignement sous anticoagulant oral direct et AINS.",
        "recommendation": "Éviter l'ibuprofène et privilégier une alternative validée par le médecin.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "rivaroxaban",
        "molecule_b": "ibuprofen",
        "severity": "HIGH",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Risque hémorragique augmenté par l'association rivaroxaban + ibuprofène.",
        "recommendation": "Consulter un médecin avant toute prise d'AINS.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "clopidogrel",
        "molecule_b": "omeprazole",
        "severity": "MODERATE",
        "interaction_type": "METABOLIC",
        "min_spacing_hours": 0.0,
        "description": "L'oméprazole inhibe le CYP2C19 nécessaire à l'activation du clopidogrel, réduisant potentiellement son effet antiagrégant.",
        "recommendation": "Discuter avec le médecin d'un IPP alternatif ayant moins d'impact sur le CYP2C19 (ex. pantoprazole).",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "tramadol",
        "molecule_b": "fluoxetine",
        "severity": "HIGH",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Risque de syndrome sérotoninergique et d'abaissement du seuil épileptogène, plus inhibition du métabolisme du tramadol (CYP2D6).",
        "recommendation": "Association à risque nécessitant un avis médical.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "ramipril",
        "molecule_b": "ibuprofen",
        "severity": "MODERATE",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Les AINS diminuent l'effet antihypertenseur des IEC et augmentent le risque d'insuffisance rénale aiguë (surtout si déshydratation ou diurétique associé).",
        "recommendation": "Limiter la durée d'utilisation de l'AINS et surveiller la pression artérielle et la fonction rénale.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "ramipril",
        "molecule_b": "spironolactone",
        "severity": "HIGH",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Risque d'hyperkaliémie potentiellement grave par addition d'effets épargneurs de potassium.",
        "recommendation": "Surveillance biologique régulière de la kaliémie et de la créatinine indispensable.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "furosemide",
        "molecule_b": "digoxin",
        "severity": "MODERATE",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "L'hypokaliémie induite par le furosémide augmente fortement la toxicité cardiaque de la digoxine.",
        "recommendation": "Surveiller régulièrement la kaliémie et les signes de toxicité digitalique.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "simvastatin",
        "molecule_b": "azithromycin",
        "severity": "MODERATE",
        "interaction_type": "METABOLIC",
        "min_spacing_hours": 0.0,
        "description": "Risque accru de toxicité musculaire (myalgies, rhabdomyolyse) lors de l'association statine + macrolide.",
        "recommendation": "Signaler toute douleur musculaire inexpliquée au médecin.",
        "source": "Curated Clinical Guidelines",
    },
    {
        "molecule_a": "ibuprofen",
        "molecule_b": "acetylsalicylic_acid",
        "severity": "MODERATE",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 2.0,
        "description": "L'ibuprofène peut réduire l'effet antiagrégant cardioprotecteur de l'aspirine à faible dose et majore le risque d'ulcère gastrique.",
        "recommendation": "Éviter l'association régulière ; si ponctuelle, prendre l'aspirine au moins 2h avant l'ibuprofène.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
    {
        "molecule_a": "ibuprofen",
        "molecule_b": "prednisone",
        "severity": "MODERATE",
        "interaction_type": "PHARMACODYNAMIC",
        "min_spacing_hours": 0.0,
        "description": "Majoration du risque d'ulcère et d'hémorragie gastro-intestinale.",
        "recommendation": "Association à éviter ou à encadrer par un gastroprotecteur sur avis médical.",
        "source": "Curated Clinical Guidelines",
    },
    {
        "molecule_a": "ibuprofen",
        "molecule_b": "diclofenac",
        "severity": "HIGH",
        "interaction_type": "DUPLICATE_CLASS",
        "min_spacing_hours": 0.0,
        "description": "Redondance thérapeutique : association de deux AINS sans bénéfice supplémentaire mais avec un risque digestif et rénal cumulé élevé.",
        "recommendation": "Ne jamais associer deux anti-inflammatoires non stéroïdiens simultanément.",
        "source": "Curated Clinical Guidelines",
    },
    {
        "molecule_a": "paracetamol",
        "molecule_b": "warfarin",
        "severity": "LOW",
        "interaction_type": "METABOLIC",
        "min_spacing_hours": 0.0,
        "description": "À forte dose répétée (> 2 g/jour sur plusieurs jours), le paracétamol peut potentialiser légèrement l'effet de la warfarine.",
        "recommendation": "Rester à la dose minimale efficace et contrôler l'INR en cas de prise prolongée.",
        "source": "Curated Clinical Guidelines / OpenFDA",
    },
]

# OpenFDA English generic name lookup mapping to our canonical DCIs
OPENFDA_DCI_ALIASES: Dict[str, str] = {
    "acetaminophen": "paracetamol",
    "paracetamol": "paracetamol",
    "ibuprofen": "ibuprofen",
    "aspirin": "acetylsalicylic_acid",
    "warfarin": "warfarin",
    "levothyroxine": "levothyroxine",
    "ferrous sulfate": "ferrous_sulfate",
    "calcium carbonate": "calcium",
    "ciprofloxacin": "ciprofloxacin",
    "amoxicillin": "amoxicillin",
    "omeprazole": "omeprazole",
    "metformin": "metformin",
    "simvastatin": "simvastatin",
    "atorvastatin": "atorvastatin",
    "clopidogrel": "clopidogrel",
    "tramadol": "tramadol",
    "fluoxetine": "fluoxetine",
    "furosemide": "furosemide",
    "digoxin": "digoxin",
    "ramipril": "ramipril",
    "spironolactone": "spironolactone",
    "alendronate": "alendronate",
    "prednisone": "prednisone",
    "doxycycline": "doxycycline",
}


def fetch_openfda_label_interactions(
    molecule_names: List[str], timeout: float = 6.0
) -> List[Dict[str, Any]]:
    """Query OpenFDA Drug Label API and extract mentioned drug-drug interactions."""
    discovered: List[Dict[str, Any]] = []
    seen_pairs: set[Tuple[str, str]] = set()

    for query_name in molecule_names:
        canonical_a = OPENFDA_DCI_ALIASES.get(query_name.lower())
        if not canonical_a:
            continue
        try:
            resp = requests.get(
                OPENFDA_ENDPOINT,
                params={
                    "search": f'openfda.generic_name:"{query_name}"',
                    "limit": 1,
                },
                timeout=timeout,
            )
            if resp.status_code != 200:
                logger.warning("OpenFDA returned %s for %s", resp.status_code, query_name)
                continue

            results = resp.json().get("results", [])
            if not results:
                continue

            label = results[0]
            interaction_texts = label.get("drug_interactions", [])
            combined_text = " ".join(interaction_texts)
            lowered = combined_text.lower()

            for alias, canonical_b in OPENFDA_DCI_ALIASES.items():
                if canonical_b == canonical_a:
                    continue
                if re.search(rf"\b{re.escape(alias)}\b", lowered):
                    pair = tuple(sorted((canonical_a, canonical_b)))
                    if pair in seen_pairs:
                        continue
                    seen_pairs.add(pair)

                    # Extract a short relevant snippet around the mention
                    match = re.search(
                        rf"([^.]*\b{re.escape(alias)}\b[^.]*\.)",
                        combined_text,
                        flags=re.IGNORECASE,
                    )
                    snippet = match.group(1).strip() if match else f"Mentioned in OpenFDA label for {query_name}."
                    snippet = re.sub(r"\s+", " ", snippet)[:320]

                    discovered.append(
                        {
                            "molecule_a": pair[0],
                            "molecule_b": pair[1],
                            "severity": "MODERATE",
                            "interaction_type": "PHARMACODYNAMIC",
                            "min_spacing_hours": 0.0,
                            "description": f"[OpenFDA] {snippet}",
                            "recommendation": "Vérifier l'association avec votre médecin ou pharmacien.",
                            "source": "OpenFDA Drug Label API",
                        }
                    )
        except requests.RequestException as exc:
            logger.warning("OpenFDA request failed for %s: %s", query_name, exc)

    return discovered


def build_datasets(use_openfda: bool = True, output_dir: Path = DATA_DIR) -> Dict[str, Any]:
    """Generate JSON datasets in `output_dir` and return build statistics."""
    output_dir.mkdir(parents=True, exist_ok=True)

    # 1. Brands -> DCI mapping
    brands_path = output_dir / "brands_to_dci.json"
    brands_payload = {
        "molecules": CURATED_BRANDS_TO_DCI,
        "flat_lookup": {
            alias.lower(): dci
            for dci, info in CURATED_BRANDS_TO_DCI.items()
            for alias in info["brands"]
        },
    }
    brands_path.write_text(json.dumps(brands_payload, indent=2, ensure_ascii=False), encoding="utf-8")

    # 2. Max daily doses
    doses_path = output_dir / "max_daily_doses.json"
    doses_path.write_text(
        json.dumps(CURATED_MAX_DAILY_DOSES, indent=2, ensure_ascii=False),
        encoding="utf-8",
    )

    # 3. Interactions (curated clinical priority + OpenFDA enrichment)
    merged_by_pair: Dict[Tuple[str, str], Dict[str, Any]] = {}
    for item in CURATED_INTERACTIONS:
        pair = tuple(sorted((item["molecule_a"], item["molecule_b"])))
        merged_by_pair[pair] = dict(item)

    openfda_added = 0
    if use_openfda:
        logger.info("Fetching supplementary drug interaction labels from OpenFDA...")
        target_queries = [
            "warfarin", "levothyroxine", "ciprofloxacin", "ibuprofen",
            "metformin", "omeprazole", "clopidogrel", "tramadol", "digoxin",
        ]
        fda_items = fetch_openfda_label_interactions(target_queries)
        for item in fda_items:
            pair = tuple(sorted((item["molecule_a"], item["molecule_b"])))
            if pair not in merged_by_pair:
                merged_by_pair[pair] = item
                openfda_added += 1

    interactions_list = sorted(
        merged_by_pair.values(),
        key=lambda x: (x["severity"], x["molecule_a"], x["molecule_b"]),
    )
    interactions_path = output_dir / "interactions.json"
    interactions_path.write_text(
        json.dumps(interactions_list, indent=2, ensure_ascii=False),
        encoding="utf-8",
    )

    stats = {
        "molecules_count": len(CURATED_BRANDS_TO_DCI),
        "flat_aliases_count": len(brands_payload["flat_lookup"]),
        "max_doses_count": len(CURATED_MAX_DAILY_DOSES),
        "interactions_count": len(interactions_list),
        "openfda_enriched_count": openfda_added,
    }
    logger.info("Dataset build complete: %s", stats)
    return stats


def main(argv: Optional[List[str]] = None) -> None:
    parser = argparse.ArgumentParser(description="Build MedGuard AI clinical datasets.")
    parser.add_argument(
        "--offline",
        action="store_true",
        help="Skip OpenFDA HTTP requests and build directly from curated clinical rules.",
    )
    args = parser.parse_args(argv)
    build_datasets(use_openfda=not args.offline)


if __name__ == "__main__":
    main()
