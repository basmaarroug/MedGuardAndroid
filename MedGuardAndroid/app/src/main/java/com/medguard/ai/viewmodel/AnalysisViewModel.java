package com.medguard.ai.viewmodel;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.medguard.ai.auth.AuthRepository;
import com.medguard.ai.model.AnalysisResponse;

/** Activity-scoped analysis state persisted separately for each authenticated user. */
public class AnalysisViewModel extends AndroidViewModel {
    private static final String PREFS_NAME = "medguard_analysis_prefs";
    private static final String KEY_PREFIX = "last_analysis_json_";
    private final SharedPreferences prefs;
    private final Gson gson = new Gson();
    private final MutableLiveData<AnalysisResponse> analysisLiveData = new MutableLiveData<>();
    private final String userId;

    public AnalysisViewModel(@NonNull Application application) {
        super(application);
        prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        userId = new AuthRepository(application).getCurrentUserId();
        restoreLastAnalysis();
    }

    private String key() {
        return KEY_PREFIX + userId;
    }

    public LiveData<AnalysisResponse> getAnalysisResponse() {
        return analysisLiveData;
    }

    public void setAnalysisResponse(AnalysisResponse response) {
        analysisLiveData.setValue(response);
        if (response == null) prefs.edit().remove(key()).apply();
        else prefs.edit().putString(key(), gson.toJson(response)).apply();
    }

    /** Clears only this ViewModel's visible state; the user's saved analysis remains intact. */
    public void clearInMemory() {
        analysisLiveData.setValue(null);
    }

    /** Explicitly deletes the currently signed-in user's saved analysis. */
    public void clearAnalysisResponse() {
        setAnalysisResponse(null);
    }

    private void restoreLastAnalysis() {
        String json = prefs.getString(key(), null);
        if (json == null || json.isEmpty()) return;
        try {
            AnalysisResponse restored = gson.fromJson(json, AnalysisResponse.class);
            if (restored != null) analysisLiveData.setValue(restored);
        } catch (JsonSyntaxException ignored) {
            prefs.edit().remove(key()).apply();
        }
    }
}
