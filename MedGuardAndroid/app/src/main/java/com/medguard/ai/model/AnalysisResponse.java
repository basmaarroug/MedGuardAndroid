package com.medguard.ai.model;

import com.google.gson.annotations.SerializedName;
import java.util.ArrayList;
import java.util.List;

/**
 * Modèles Java correspondant strictement aux schémas Pydantic v2 du backend FastAPI.
 */
public class AnalysisResponse {

    @SerializedName("status")
    public String status;

    @SerializedName("raw_ocr_texts")
    public List<String> rawOcrTexts = new ArrayList<>();

    @SerializedName("medications")
    public List<DetectedMedication> medications = new ArrayList<>();

    @SerializedName("alerts")
    public List<InteractionAlert> alerts = new ArrayList<>();

    @SerializedName("schedule")
    public List<MedicationScheduleItem> schedule = new ArrayList<>();

    @SerializedName("safety_score")
    public int safetyScore;

    @SerializedName("safety_level")
    public String safetyLevel;

    @SerializedName("summary")
    public String summary;

    @SerializedName("processing_time_ms")
    public double processingTimeMs;

    @SerializedName("patient_profile")
    public PatientProfile patientProfile;

    public static class DetectedMedication {
        @SerializedName("id")
        public String id;

        @SerializedName("raw_name")
        public String rawName;

        @SerializedName("canonical_dci")
        public String canonicalDci;

        @SerializedName("display_name")
        public String displayName;

        @SerializedName("brand_matched")
        public String brandMatched;

        @SerializedName("dosage_value")
        public Double dosageValue;

        @SerializedName("dosage_unit")
        public String dosageUnit;

        @SerializedName("dosage_mg")
        public Double dosageMg;

        @SerializedName("frequency_per_day")
        public int frequencyPerDay = 1;

        @SerializedName("moments")
        public List<String> moments = new ArrayList<>();

        @SerializedName("daily_total_mg")
        public Double dailyTotalMg;

        @SerializedName("confidence")
        public double confidence = 0.85;

        @SerializedName("source_image")
        public String sourceImage;

        @SerializedName("needs_review")
        public boolean needsReview;
    }

    public static class InteractionAlert {
        @SerializedName("alert_id")
        public String alertId;

        @SerializedName("severity")
        public String severity; // HIGH, MODERATE, LOW

        @SerializedName("interaction_type")
        public String interactionType;

        @SerializedName("medications_involved")
        public List<String> medicationsInvolved = new ArrayList<>();

        @SerializedName("raw_names_involved")
        public List<String> rawNamesInvolved = new ArrayList<>();

        @SerializedName("title")
        public String title;

        @SerializedName("description")
        public String description;

        @SerializedName("recommendation")
        public String recommendation;

        @SerializedName("min_spacing_hours")
        public Double minSpacingHours;
    }

    public static class MedicationScheduleItem {
        @SerializedName("medication_id")
        public String medicationId;

        @SerializedName("medication_name")
        public String medicationName;

        @SerializedName("canonical_dci")
        public String canonicalDci;

        @SerializedName("dosage")
        public String dosage;

        @SerializedName("scheduled_time")
        public String scheduledTime;

        @SerializedName("original_time")
        public String originalTime;

        @SerializedName("was_shifted")
        public boolean wasShifted;

        @SerializedName("shift_reason")
        public String shiftReason;

        @SerializedName("instructions")
        public String instructions;
    }

    public static class RecheckRequest {
        @SerializedName("medications")
        public List<DetectedMedication> medications;

        @SerializedName("patient_profile")
        public PatientProfile patientProfile;

        public RecheckRequest(List<DetectedMedication> medications) {
            this(medications, null);
        }

        public RecheckRequest(List<DetectedMedication> medications, PatientProfile patientProfile) {
            this.medications = medications;
            this.patientProfile = patientProfile;
        }
    }

    public static class ExportPdfRequest {
        @SerializedName("status")
        public String status;

        @SerializedName("raw_ocr_texts")
        public List<String> rawOcrTexts = new ArrayList<>();

        @SerializedName("medications")
        public List<DetectedMedication> medications = new ArrayList<>();

        @SerializedName("alerts")
        public List<InteractionAlert> alerts = new ArrayList<>();

        @SerializedName("schedule")
        public List<MedicationScheduleItem> schedule = new ArrayList<>();

        @SerializedName("safety_score")
        public int safetyScore;

        @SerializedName("safety_level")
        public String safetyLevel;

        @SerializedName("summary")
        public String summary;

        @SerializedName("processing_time_ms")
        public double processingTimeMs;

        @SerializedName("patient_profile")
        public PatientProfile patientProfile;

        public ExportPdfRequest(AnalysisResponse response, PatientProfile patientProfile) {
            if (response != null) {
                this.status = response.status;
                if (response.rawOcrTexts != null) this.rawOcrTexts = response.rawOcrTexts;
                if (response.medications != null) this.medications = response.medications;
                if (response.alerts != null) this.alerts = response.alerts;
                if (response.schedule != null) this.schedule = response.schedule;
                this.safetyScore = response.safetyScore;
                this.safetyLevel = response.safetyLevel;
                this.summary = response.summary;
                this.processingTimeMs = response.processingTimeMs;
            }
            this.patientProfile = patientProfile;
        }
    }

    public static class HealthResponse {
        @SerializedName("status")
        public String status;

        @SerializedName("service")
        public String service;

        @SerializedName("version")
        public String version;

        @SerializedName("graph_nodes")
        public int graphNodes;

        @SerializedName("graph_edges")
        public int graphEdges;

        @SerializedName("known_molecules")
        public int knownMolecules;
    }
}
