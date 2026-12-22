package com.medguard.ai.accessibility;

import android.content.Context;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.medguard.ai.model.AnalysisResponse;
import com.medguard.ai.model.AnalysisResponse.InteractionAlert;
import com.medguard.ai.model.AnalysisResponse.MedicationScheduleItem;
import com.medguard.ai.network.MedGuardApi;
import com.medguard.ai.network.RetrofitClient;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * English neural TTS with local Android TextToSpeech fallback.
 * Reads the safety score, critical alerts, and daily schedule in priority order.
 */
public final class SummarySpeechHelper implements TextToSpeech.OnInitListener {

    public interface SpeechStateListener {
        void onSpeakingStateChanged(boolean isSpeaking);
        void onSpeechUnavailable();
    }

    private static final String UTTERANCE_FINAL_ID = "medguard_summary_final";
    private static final String UTTERANCE_CHUNK_PREFIX = "medguard_summary_chunk_";

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();
    private final Object audioFileLock = new Object();
    @Nullable
    private SpeechStateListener listener;
    @Nullable
    private TextToSpeech tts;
    @Nullable
    private MediaPlayer mediaPlayer;
    @Nullable
    private volatile File currentAudioFile;

    private boolean isInitialized = false;
    private boolean isUnavailable = false;
    private boolean isSpeaking = false;
    private volatile int speechGeneration = 0;
    @Nullable
    private String pendingSpeechText;
    @Nullable
    private String currentSpeechText;

    public SummarySpeechHelper(@NonNull Context context, @Nullable SpeechStateListener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
        this.tts = new TextToSpeech(this.appContext, this);
    }

    @Override
    public void onInit(int status) {
        if (tts == null) {
            return;
        }
        if (status != TextToSpeech.SUCCESS) {
            reportSpeechUnavailable();
            return;
        }

        int languageStatus = tts.setLanguage(Locale.US);
        if (languageStatus == TextToSpeech.LANG_MISSING_DATA
                || languageStatus == TextToSpeech.LANG_NOT_SUPPORTED) {
            languageStatus = tts.setLanguage(Locale.UK);
        }
        if (languageStatus == TextToSpeech.LANG_MISSING_DATA
                || languageStatus == TextToSpeech.LANG_NOT_SUPPORTED) {
            reportSpeechUnavailable();
            return;
        }

        isInitialized = true;
        tts.setSpeechRate(0.95f);
        tts.setPitch(1.0f);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override
            public void onStart(String utteranceId) {
                notifySpeaking(true);
            }

            @Override
            public void onDone(String utteranceId) {
                if (UTTERANCE_FINAL_ID.equals(utteranceId)) {
                    notifySpeaking(false);
                    deleteCurrentAudioFile();
                }
            }

            @Override
            public void onError(String utteranceId) {
                notifySpeaking(false);
                deleteCurrentAudioFile();
            }

            @Override
            public void onStop(String utteranceId, boolean interrupted) {
                notifySpeaking(false);
                deleteCurrentAudioFile();
            }
        });

        if (pendingSpeechText != null) {
            String textToSpeak = pendingSpeechText;
            pendingSpeechText = null;
            speakSummaryInternal(textToSpeak);
        }
    }

    private void reportSpeechUnavailable() {
        isUnavailable = true;
        notifySpeaking(false);
        if (listener != null) {
            mainHandler.post(() -> {
                if (listener != null) {
                    listener.onSpeechUnavailable();
                }
            });
        }
    }

    public boolean isSpeaking() {
        return isSpeaking;
    }

    public boolean speakSummary(@Nullable AnalysisResponse data) {
        if (data == null || data.medications == null || data.medications.isEmpty()) {
            return false;
        }
        if (isUnavailable || tts == null) {
            if (listener != null) {
                listener.onSpeechUnavailable();
            }
            return false;
        }

        stop();
        currentSpeechText = buildSpokenSummary(data);
        if (!isInitialized) {
            pendingSpeechText = currentSpeechText;
            notifySpeaking(true);
            return true;
        }

        speakSummaryInternal(currentSpeechText);
        return true;
    }

    private void speakSummaryInternal(@NonNull String text) {
        currentSpeechText = text;
        if (tts == null || !isInitialized) {
            pendingSpeechText = text;
            return;
        }

        int generation = speechGeneration;
        notifySpeaking(true);
        MedGuardApi api = RetrofitClient.getApi();
        api.getNeuralSpeech(new MedGuardApi.TtsRequest(text)).enqueue(new Callback<ResponseBody>() {
            @Override
            public void onResponse(
                    @NonNull Call<ResponseBody> call,
                    @NonNull Response<ResponseBody> response
            ) {
                if (generation != speechGeneration) {
                    if (response.body() != null) response.body().close();
                    return;
                }
                if (!response.isSuccessful() || response.body() == null) {
                    fallbackToLocalTts(currentSpeechText, generation);
                    return;
                }

                ResponseBody body = response.body();
                ioExecutor.execute(() -> {
                    File audioFile = null;
                    try (ResponseBody responseBody = body;
                         InputStream inputStream = responseBody.byteStream()) {
                        audioFile = createUniqueAudioFile();
                        if (!trackAudioFile(audioFile, generation)) {
                            deleteAudioFile(audioFile);
                            return;
                        }
                        try (FileOutputStream outputStream = new FileOutputStream(audioFile)) {
                            byte[] buffer = new byte[8192];
                            int read;
                            while ((read = inputStream.read(buffer)) != -1) {
                                outputStream.write(buffer, 0, read);
                            }
                            outputStream.flush();
                        }

                        File completedFile = audioFile;
                        mainHandler.post(() -> {
                            if (generation != speechGeneration) {
                                deleteTrackedAudioFile(completedFile);
                            } else if (completedFile.length() < 1000) {
                                deleteTrackedAudioFile(completedFile);
                                fallbackToLocalTts(currentSpeechText, generation);
                            } else {
                                playNeuralAudio(completedFile, generation);
                            }
                        });
                    } catch (Exception e) {
                        if (audioFile != null) deleteTrackedAudioFile(audioFile);
                        mainHandler.post(() -> fallbackToLocalTts(currentSpeechText, generation));
                    }
                });
            }

            @Override
            public void onFailure(
                    @NonNull Call<ResponseBody> call,
                    @NonNull Throwable throwable
            ) {
                fallbackToLocalTts(currentSpeechText, generation);
            }
        });
    }

    private void playNeuralAudio(@NonNull File audioFile, int generation) {
        if (generation != speechGeneration) {
            deleteAudioFile(audioFile);
            return;
        }
        if (currentAudioFile != audioFile) {
            deleteCurrentAudioFile();
            currentAudioFile = audioFile;
        }
        releaseMediaPlayer();

        try {
            MediaPlayer player = new MediaPlayer();
            mediaPlayer = player;
            player.setDataSource(audioFile.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                if (generation != speechGeneration) {
                    releaseMediaPlayer();
                    deleteCurrentAudioFile();
                    return;
                }
                mp.start();
                notifySpeaking(true);
            });
            player.setOnCompletionListener(mp -> {
                releaseMediaPlayer();
                deleteCurrentAudioFile();
                notifySpeaking(false);
            });
            player.setOnErrorListener((mp, what, extra) -> {
                releaseMediaPlayer();
                deleteCurrentAudioFile();
                fallbackToLocalTts(currentSpeechText, generation);
                return true;
            });
            player.prepareAsync();
        } catch (Exception e) {
            releaseMediaPlayer();
            deleteCurrentAudioFile();
            fallbackToLocalTts(currentSpeechText, generation);
        }
    }

    private void fallbackToLocalTts(@Nullable String text, int generation) {
        if (generation != speechGeneration) {
            return;
        }
        deleteCurrentAudioFile();
        if (text == null || text.isEmpty() || tts == null || !isInitialized) {
            reportSpeechUnavailable();
            return;
        }

        List<String> chunks = splitIntoChunks(
                text,
                Math.max(500, TextToSpeech.getMaxSpeechInputLength() - 200)
        );
        if (chunks.isEmpty()) {
            notifySpeaking(false);
            return;
        }

        for (int i = 0; i < chunks.size(); i++) {
            boolean isFirst = i == 0;
            boolean isLast = i == chunks.size() - 1;
            int queueMode = isFirst ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            String utteranceId = isLast ? UTTERANCE_FINAL_ID : UTTERANCE_CHUNK_PREFIX + i;
            int result = tts.speak(chunks.get(i), queueMode, null, utteranceId);
            if (result == TextToSpeech.ERROR) {
                notifySpeaking(false);
                return;
            }
        }
        notifySpeaking(true);
    }

    @NonNull
    private File createUniqueAudioFile() throws java.io.IOException {
        long timestamp = System.currentTimeMillis();
        File file = new File(appContext.getCacheDir(), "tts_speech_" + timestamp + ".mp3");
        while (file.exists()) {
            timestamp++;
            file = new File(appContext.getCacheDir(), "tts_speech_" + timestamp + ".mp3");
        }
        if (!file.createNewFile()) {
            throw new java.io.IOException("Could not create temporary speech file");
        }
        return file;
    }

    private boolean trackAudioFile(@NonNull File file, int generation) {
        synchronized (audioFileLock) {
            if (generation != speechGeneration) {
                return false;
            }
            currentAudioFile = file;
            return true;
        }
    }

    private void deleteCurrentAudioFile() {
        File file;
        synchronized (audioFileLock) {
            file = currentAudioFile;
            currentAudioFile = null;
        }
        deleteAudioFile(file);
    }

    private void deleteTrackedAudioFile(@NonNull File file) {
        synchronized (audioFileLock) {
            if (currentAudioFile == file) {
                currentAudioFile = null;
            }
        }
        deleteAudioFile(file);
    }

    private void deleteAudioFile(@Nullable File file) {
        if (file != null && file.exists() && !file.delete()) {
            file.deleteOnExit();
        }
    }

    private void releaseMediaPlayer() {
        MediaPlayer player = mediaPlayer;
        mediaPlayer = null;
        if (player != null) {
            try {
                player.setOnPreparedListener(null);
                player.setOnCompletionListener(null);
                player.setOnErrorListener(null);
                player.release();
            } catch (Exception ignored) {
            }
        }
    }

    public void stop() {
        synchronized (audioFileLock) {
            speechGeneration++;
        }
        pendingSpeechText = null;
        currentSpeechText = null;
        if (tts != null) {
            tts.stop();
        }
        releaseMediaPlayer();
        deleteCurrentAudioFile();
        notifySpeaking(false);
    }

    public void shutdown() {
        stop();
        ioExecutor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
        if (tts != null) {
            tts.shutdown();
            tts = null;
        }
        isInitialized = false;
        isSpeaking = false;
        listener = null;
    }

    private void notifySpeaking(boolean speaking) {
        isSpeaking = speaking;
        if (listener != null) {
            mainHandler.post(() -> {
                if (listener != null) {
                    listener.onSpeakingStateChanged(speaking);
                }
            });
        }
    }

    @NonNull
    public static String buildSpokenSummary(@NonNull AnalysisResponse data) {
        StringBuilder sb = new StringBuilder();

        // 1. Global Safety Score
        int score = Math.max(0, Math.min(100, data.safetyScore));
        String levelLabel = spokenSafetyLevel(data.safetyLevel, score);
        sb.append("MedGuard treatment summary. ")
                .append("Your overall safety score is ")
                .append(score)
                .append(" out of 100, level ")
                .append(levelLabel)
                .append(". ");

        // 2. Critical alerts prioritized (allergies, HIGH interactions, overdoses)
        List<InteractionAlert> sortedAlerts = new ArrayList<>();
        if (data.alerts != null) {
            sortedAlerts.addAll(data.alerts);
            sortedAlerts.sort((a, b) -> Integer.compare(alertPriorityRank(a), alertPriorityRank(b)));
        }

        List<InteractionAlert> criticalAlerts = new ArrayList<>();
        List<InteractionAlert> otherAlerts = new ArrayList<>();
        for (InteractionAlert alert : sortedAlerts) {
            if (isCriticalAlert(alert)) {
                criticalAlerts.add(alert);
            } else {
                otherAlerts.add(alert);
            }
        }

        if (criticalAlerts.isEmpty() && otherAlerts.isEmpty()) {
            sb.append("No critical alerts, dangerous interactions, or overdoses detected. ");
        } else {
            if (!criticalAlerts.isEmpty()) {
                sb.append("Warning, ")
                        .append(criticalAlerts.size())
                        .append(criticalAlerts.size() > 1 ? " priority alerts detected. " : " priority alert detected. ");
                for (InteractionAlert alert : criticalAlerts) {
                    appendAlertSpeech(sb, alert, true);
                }
            }
            if (!otherAlerts.isEmpty()) {
                sb.append(otherAlerts.size())
                        .append(otherAlerts.size() > 1 ? " additional alerts. " : " additional alert. ");
                for (InteractionAlert alert : otherAlerts) {
                    appendAlertSpeech(sb, alert, false);
                }
            }
        }

        // 3. Daily schedule times
        if (data.schedule != null && !data.schedule.isEmpty()) {
            List<MedicationScheduleItem> sortedSchedule = new ArrayList<>(data.schedule);
            sortedSchedule.sort((a, b) -> {
                String ta = a.scheduledTime != null ? a.scheduledTime : "99:99";
                String tb = b.scheduledTime != null ? b.scheduledTime : "99:99";
                return ta.compareTo(tb);
            });

            sb.append("Here is your daily schedule. ");
            for (MedicationScheduleItem item : sortedSchedule) {
                String spokenTime = formatTimeForSpeech(item.scheduledTime);
                String medName = item.medicationName != null ? item.medicationName : item.canonicalDci;
                sb.append("At ").append(spokenTime).append(": ").append(medName);
                if (item.dosage != null && !item.dosage.isEmpty()) {
                    sb.append(", ").append(item.dosage);
                }
                if (item.wasShifted && item.shiftReason != null && !item.shiftReason.isEmpty()) {
                    sb.append(". Shifted time: ").append(item.shiftReason);
                } else if (item.instructions != null && !item.instructions.isEmpty()) {
                    sb.append(". ").append(item.instructions);
                }
                sb.append(". ");
            }
        }

        return sb.toString().trim();
    }

    private static void appendAlertSpeech(StringBuilder sb, InteractionAlert alert, boolean critical) {
        if (critical) {
            sb.append("Critical alert: ");
        }
        if (alert.title != null && !alert.title.isEmpty()) {
            sb.append(alert.title).append(". ");
        }
        if (critical && alert.description != null && !alert.description.isEmpty()) {
            sb.append(alert.description).append(" ");
        }
        if (alert.recommendation != null && !alert.recommendation.isEmpty()) {
            sb.append("Recommendation: ").append(alert.recommendation).append(" ");
        }
    }

    private static boolean isCriticalAlert(InteractionAlert alert) {
        if (alert == null) return false;
        String sev = alert.severity != null ? alert.severity.toUpperCase(Locale.ROOT) : "";
        String type = alert.interactionType != null ? alert.interactionType.toUpperCase(Locale.ROOT) : "";
        String title = alert.title != null ? alert.title.toLowerCase(Locale.ENGLISH) : "";
        String desc = alert.description != null ? alert.description.toLowerCase(Locale.ENGLISH) : "";
        return "HIGH".equals(sev)
                || "OVERDOSE".equals(type)
                || title.contains("allerg")
                || desc.contains("allerg");
    }

    private static int alertPriorityRank(InteractionAlert alert) {
        if (alert == null) return 9;
        String title = alert.title != null ? alert.title.toLowerCase(Locale.ENGLISH) : "";
        String desc = alert.description != null ? alert.description.toLowerCase(Locale.ENGLISH) : "";
        String type = alert.interactionType != null ? alert.interactionType.toUpperCase(Locale.ROOT) : "";
        String sev = alert.severity != null ? alert.severity.toUpperCase(Locale.ROOT) : "";

        if (title.contains("allerg") || desc.contains("allerg")) return 0;
        if ("OVERDOSE".equals(type)) return 1;
        if ("HIGH".equals(sev)) return 2;
        if ("MODERATE".equals(sev)) return 3;
        return 4;
    }

    private static String spokenSafetyLevel(@Nullable String level, int score) {
        if ("DANGER".equalsIgnoreCase(level) || score < 50) {
            return "danger";
        }
        if ("CAUTION".equalsIgnoreCase(level) || score < 80) {
            return "caution";
        }
        return "safe";
    }

    private static String formatTimeForSpeech(@Nullable String hhmm) {
        if (hhmm == null || !hhmm.contains(":")) {
            return "time unspecified";
        }
        String[] parts = hhmm.split(":");
        try {
            int hour = Integer.parseInt(parts[0].trim());
            int min = Integer.parseInt(parts[1].trim());
            if (min == 0) {
                return hour + " o'clock";
            }
            return String.format(Locale.US, "%d:%02d", hour, min);
        } catch (NumberFormatException e) {
            return hhmm;
        }
    }

    private static List<String> splitIntoChunks(String text, int maxLen) {
        List<String> chunks = new ArrayList<>();
        String remaining = text.trim();
        while (remaining.length() > maxLen) {
            int splitAt = remaining.lastIndexOf(". ", maxLen);
            if (splitAt <= 0) {
                splitAt = remaining.lastIndexOf(' ', maxLen);
            }
            if (splitAt <= 0) {
                splitAt = maxLen;
            } else {
                splitAt += 1;
            }
            chunks.add(remaining.substring(0, splitAt).trim());
            remaining = remaining.substring(splitAt).trim();
        }
        if (!remaining.isEmpty()) {
            chunks.add(remaining);
        }
        return chunks;
    }
}