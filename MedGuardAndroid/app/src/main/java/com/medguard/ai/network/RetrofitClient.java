package com.medguard.ai.network;

import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.logging.HttpLoggingInterceptor;
import retrofit2.Retrofit;
import retrofit2.converter.gson.GsonConverterFactory;

/**
 * Singleton Retrofit configuré avec timeout étendu (60s) pour l'inférence OCR + NLP.
 */
public final class RetrofitClient {

    private static volatile MedGuardApi instance;

    private RetrofitClient() {
    }

    public static MedGuardApi getApi() {
        if (instance == null) {
            synchronized (RetrofitClient.class) {
                if (instance == null) {
                    HttpLoggingInterceptor logging = new HttpLoggingInterceptor();
                    logging.setLevel(HttpLoggingInterceptor.Level.BASIC);

                    OkHttpClient okHttpClient = new OkHttpClient.Builder()
                            .connectTimeout(600, TimeUnit.SECONDS)
                            .readTimeout(600, TimeUnit.SECONDS)
                            .writeTimeout(600, TimeUnit.SECONDS)
                            .addInterceptor(logging)
                            .build();

                    Retrofit retrofit = new Retrofit.Builder()
                            .baseUrl(MedGuardApi.BASE_URL)
                            .client(okHttpClient)
                            .addConverterFactory(GsonConverterFactory.create())
                            .build();

                    instance = retrofit.create(MedGuardApi.class);
                }
            }
        }
        return instance;
    }
}
