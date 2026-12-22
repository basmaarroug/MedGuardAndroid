package com.medguard.ai.data;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.medguard.ai.auth.AuthRepository;
import com.medguard.ai.model.PatientProfile;
import okhttp3.MediaType;
import okhttp3.RequestBody;

/** Local patient profile storage namespaced by the active account's stable ID. */
public final class PatientProfilePrefs {
    private static final String PREFS_NAME = "medguard_patient_profile_prefs";
    private static final String KEY_PROFILE_JSON = "patient_profile_json";
    private final SharedPreferences prefs;
    private final Gson gson = new Gson();

    public PatientProfilePrefs(@NonNull Context context) {
        Context app = context.getApplicationContext();
        String userId = new AuthRepository(app).getCurrentUserId();
        prefs = app.getSharedPreferences(PREFS_NAME + "_" + userId, Context.MODE_PRIVATE);
    }

    @NonNull
    public PatientProfile load() {
        String json = prefs.getString(KEY_PROFILE_JSON, null);
        if (json == null || json.isEmpty()) return new PatientProfile();
        try {
            PatientProfile profile = gson.fromJson(json, PatientProfile.class);
            if (profile == null) return new PatientProfile();
            if (profile.allergies == null) profile.allergies = new java.util.ArrayList<>();
            return profile;
        } catch (JsonSyntaxException e) {
            return new PatientProfile();
        }
    }

    public void save(@NonNull PatientProfile profile) {
        prefs.edit().putString(KEY_PROFILE_JSON, gson.toJson(profile)).apply();
    }

    @Nullable
    public RequestBody toMultipartBody(@Nullable PatientProfile profile) {
        if (profile == null || profile.isEmpty()) return null;
        return RequestBody.create(gson.toJson(profile), MediaType.parse("text/plain; charset=utf-8"));
    }
}
