# MedGuard AI — Backend IA (FastAPI + Computer Vision + NLP + Knowledge Graph)

Backend Python d'analyse d'ordonnances et de boîtes de médicaments pour l'application Android **MedGuard AI**.

## Architecture du projet

```text
medguard-backend/
├── app/
│   ├── __init__.py
│   ├── main.py             # API REST FastAPI (CORS, /health, /api/analyze-images, /api/recheck)
│   ├── schemas.py          # Modèles Pydantic v2 stricts
│   ├── ocr_engine.py       # Prétraitement OpenCV (Grayscale, Denoise, CLAHE) + EasyOCR ['fr', 'en']
│   ├── nlp_extractor.py    # Pipeline hybride NER (d4data/biomedical-ner-all) + Regex + RapidFuzz
│   ├── knowledge_graph.py  # Graphe NetworkX (DDI, doublons, surdosages cumulés, safety_score)
│   └── scheduler.py        # SmartMedicationScheduler (créneaux 08:00/13:00/20:00 + espacement auto)
├── data/
│   ├── build_dataset.py    # Générateur autonome OpenFDA + règles cliniques curées
│   ├── brands_to_dci.json  # Mapping noms commerciaux -> DCI
│   ├── interactions.json   # Interactions médicamenteuses & règles d'absorption
│   └── max_daily_doses.json# Doses maximales quotidiennes par molécule
├── tests/
│   └── test_medguard.py    # Tests unitaires et d'intégration API
└── requirements.txt
```

## Installation rapide

```bash
cd medguard-backend
python -m venv .venv

# Windows (PowerShell)
.\.venv\Scripts\Activate.ps1
# Linux / macOS
# source .venv/bin/activate

pip install -r requirements.txt
```

## Construction / mise à jour du jeu de données

```bash
# Avec enrichissement OpenFDA (requiert Internet)
python data/build_dataset.py

# Mode hors-ligne (règles cliniques curées uniquement)
python data/build_dataset.py --offline
```

## Démarrer le serveur FastAPI

```bash
uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload
```

Documentation interactive Swagger disponible sur `http://localhost:8000/docs`.

## Endpoints API (contrat Retrofit Android)

### 1. `GET /health`
Vérifie la disponibilité du service et les statistiques du graphe NetworkX.

### 2. `POST /api/analyze-images`
- **Content-Type** : `multipart/form-data` (`files`: liste d'images d'ordonnance et/ou boîtes).
- **Réponse (`AnalysisResponse`)** :
  - `medications`: liste des molécules détectées (`canonical_dci`, `dosage_value`, `dosage_unit`, `frequency_per_day`, `moments`, `daily_total_mg`).
  - `alerts`: interactions (`HIGH`, `MODERATE`, `LOW`), doublons et surdosages cumulés.
  - `schedule`: planning quotidien ordonné avec indicateur `was_shifted` et `shift_reason` pour les notifications Android.
  - `safety_score` (`0` à `100`) et `safety_level` (`SAFE`, `CAUTION`, `DANGER`).

### 3. `POST /api/recheck`
- **Body** : `{ "medications": [ ... ] }` (liste modifiée manuellement par le patient dans l'app Android).
- Recalcule instantanément les DCI, surdosages, alertes du graphe et le planning intelligent sans relancer l'OCR.

## Exécuter les tests

```bash
pytest -v
```
