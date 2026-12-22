package com.medguard.ai.network;

import com.medguard.ai.model.AnalysisResponse;
import java.util.List;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.GET;
import retrofit2.http.Multipart;
import retrofit2.http.POST;
import retrofit2.http.Part;

/**
 * Interface Retrofit2 vers le backend IA MedGuard (émulateur Android -> 10.0.2.2:8000).
 */
public interface MedGuardApi {

    String BASE_URL = "http://10.0.2.2:8001/";

    @GET("health")
    Call<AnalysisResponse.HealthResponse> checkHealth();

    @Multipart
    @POST("api/analyze-images")
    Call<AnalysisResponse> analyzeImages(
            @Part List<MultipartBody.Part> files,
            @Part("patient_profile") RequestBody patientProfile
    );

    @POST("api/recheck")
    Call<AnalysisResponse> recheckMedications(@Body AnalysisResponse.RecheckRequest request);

    @POST("api/export-pdf")
    Call<ResponseBody> exportPdf(@Body AnalysisResponse analysisResponse);

    public static class TtsRequest {
        @com.google.gson.annotations.SerializedName("text")
        public String text;

        @com.google.gson.annotations.SerializedName("lang")
        public String lang;

        public TtsRequest(String text) {
            this.text = text;
            this.lang = "en";
        }
    }

    @POST("api/tts")
    Call<ResponseBody> getNeuralSpeech(@Body TtsRequest request);
}
