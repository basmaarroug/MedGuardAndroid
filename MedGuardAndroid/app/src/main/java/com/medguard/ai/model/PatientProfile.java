package com.medguard.ai.model;

import com.google.gson.annotations.SerializedName;
import java.util.ArrayList;
import java.util.List;

/**
 * Profil médical du patient (allergies déclarées et situations à risque)
 * envoyé au backend FastAPI lors de /api/analyze-images et /api/recheck.
 */
public class PatientProfile {

    @SerializedName("allergies")
    public List<String> allergies = new ArrayList<>();

    @SerializedName("is_pregnant")
    public boolean isPregnant = false;

    @SerializedName("renal_insufficiency")
    public boolean renalInsufficiency = false;

    public PatientProfile() {
    }

    public PatientProfile(List<String> allergies, boolean isPregnant, boolean renalInsufficiency) {
        if (allergies != null) {
            this.allergies = new ArrayList<>(allergies);
        }
        this.isPregnant = isPregnant;
        this.renalInsufficiency = renalInsufficiency;
    }

    public boolean isEmpty() {
        return (allergies == null || allergies.isEmpty()) && !isPregnant && !renalInsufficiency;
    }
}
