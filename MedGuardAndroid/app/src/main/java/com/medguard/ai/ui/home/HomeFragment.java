package com.medguard.ai.ui.home;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;
import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.animation.DecelerateInterpolator;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.medguard.ai.R;
import com.medguard.ai.accessibility.SummarySpeechHelper;
import com.medguard.ai.auth.AuthRepository;
import com.medguard.ai.data.PatientProfilePrefs;
import com.medguard.ai.model.AnalysisResponse;
import com.medguard.ai.model.PatientProfile;
import com.medguard.ai.network.MedGuardApi;
import com.medguard.ai.network.RetrofitClient;
import com.medguard.ai.viewmodel.AnalysisViewModel;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Fragment Accueil : capture caméra/galerie avec miniatures, analyse IA, résumé du score et raccourcis.
 */
public class HomeFragment extends Fragment implements SelectedImageAdapter.OnRemoveClickListener {

    private final List<Uri> selectedImageUris = new ArrayList<>();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private Uri pendingCameraUri;
    private boolean isAnalyzing = false;
    @Nullable private ValueAnimator scoreAnimator;

    private AnalysisViewModel analysisViewModel;
    private SummarySpeechHelper speechHelper;
    @Nullable
    private AnalysisResponse latestAnalysis;

    private MaterialButton btnCamera;
    private MaterialButton btnGallery;
    private MaterialButton btnAnalyze;
    private MaterialButton btnShareDoctor;
    private TextView tvSelectedCount;
    private RecyclerView rvSelectedThumbnails;
    private SelectedImageAdapter thumbnailAdapter;
    private View layoutLoading;

    private MaterialCardView cardEmptyState;
    private MaterialCardView cardSummary;
    private CircularProgressIndicator gaugeSafetyScore;
    private TextView tvSafetyScoreValue;
    private Chip chipSafetyLevel;
    private TextView tvSafetySummary;
    private MaterialButton btnListenSummary;
    private MaterialButton btnStopSpeech;
    private MaterialButton btnShortcutMeds;
    private MaterialButton btnShortcutAlerts;
    private MaterialButton btnShortcutSchedule;

    private final ActivityResultLauncher<String> galleryLauncher =
            registerForActivityResult(new ActivityResultContracts.GetMultipleContents(), uris -> {
                if (uris != null && !uris.isEmpty()) {
                    selectedImageUris.addAll(uris);
                    updateSelectedImagesUi();
                }
            });

    private final ActivityResultLauncher<Uri> cameraLauncher =
            registerForActivityResult(new ActivityResultContracts.TakePicture(), success -> {
                if (Boolean.TRUE.equals(success) && pendingCameraUri != null) {
                    selectedImageUris.add(pendingCameraUri);
                    updateSelectedImagesUi();
                }
            });

    private final ActivityResultLauncher<String> cameraPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (Boolean.TRUE.equals(granted)) {
                    launchCameraCapture();
                } else if (isAdded()) {
                    Toast.makeText(requireContext(), R.string.error_camera_permission, Toast.LENGTH_SHORT).show();
                }
            });

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        return inflater.inflate(R.layout.fragment_home, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        analysisViewModel = new ViewModelProvider(requireActivity()).get(AnalysisViewModel.class);

        bindViews(view);
        setupSpeechHelper();
        setupThumbnails();
        setupListeners();
        updateSelectedImagesUi();
        animateHomeEntrance(view);
        attachPressFeedback(btnCamera);
        attachPressFeedback(btnGallery);
        attachPressFeedback(btnAnalyze);
        attachPressFeedback(btnListenSummary);
        attachPressFeedback(btnShareDoctor);

        analysisViewModel.getAnalysisResponse().observe(getViewLifecycleOwner(), data -> {
            latestAnalysis = data;
            if (data != null && data.medications != null && !data.medications.isEmpty()) {
                renderSummary(data);
            } else {
                if (speechHelper != null) {
                    speechHelper.stop();
                }
                showEmptyState();
            }
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        if (latestAnalysis != null && latestAnalysis.medications != null && !latestAnalysis.medications.isEmpty()) {
            renderSummary(latestAnalysis);
        }
    }

    private void setupSpeechHelper() {
        speechHelper = new SummarySpeechHelper(
                requireContext(),
                new SummarySpeechHelper.SpeechStateListener() {
                    @Override
                    public void onSpeakingStateChanged(boolean isSpeaking) {
                        if (!isAdded() || btnStopSpeech == null || btnListenSummary == null) {
                            return;
                        }
                        btnStopSpeech.setVisibility(isSpeaking ? View.VISIBLE : View.GONE);
                        btnListenSummary.setEnabled(!isSpeaking);
                    }

                    @Override
                    public void onSpeechUnavailable() {
                        if (isAdded()) {
                            showRetrySnackbar(getString(R.string.tts_unavailable));
                        }
                    }
                }
        );
    }

    private void bindViews(View root) {
        TextView tvGreeting = root.findViewById(R.id.tvGreeting);
        String firstName = new AuthRepository(requireContext()).getFirstName();
        tvGreeting.setText(firstName != null
                ? getString(R.string.greeting_named, firstName)
                : getString(R.string.greeting_default));
        TextView tvInitials = root.findViewById(R.id.tvGreetingInitials);
        if (tvInitials != null) tvInitials.setText(new AuthRepository(requireContext()).getInitials());

        btnCamera = root.findViewById(R.id.btnCamera);
        btnGallery = root.findViewById(R.id.btnGallery);
        btnAnalyze = root.findViewById(R.id.btnAnalyze);
        btnShareDoctor = root.findViewById(R.id.btnShareDoctor);
        tvSelectedCount = root.findViewById(R.id.tvSelectedCount);
        rvSelectedThumbnails = root.findViewById(R.id.rvSelectedThumbnails);
        layoutLoading = root.findViewById(R.id.layoutLoading);

        cardEmptyState = root.findViewById(R.id.cardEmptyState);
        cardSummary = root.findViewById(R.id.cardSummary);
        gaugeSafetyScore = root.findViewById(R.id.gaugeSafetyScore);
        tvSafetyScoreValue = root.findViewById(R.id.tvSafetyScoreValue);
        chipSafetyLevel = root.findViewById(R.id.chipSafetyLevel);
        tvSafetySummary = root.findViewById(R.id.tvSafetySummary);
        btnListenSummary = root.findViewById(R.id.btnListenSummary);
        btnStopSpeech = root.findViewById(R.id.btnStopSpeech);
        btnShortcutMeds = root.findViewById(R.id.btnShortcutMeds);
        btnShortcutAlerts = root.findViewById(R.id.btnShortcutAlerts);
        btnShortcutSchedule = root.findViewById(R.id.btnShortcutSchedule);
    }

    private void setupThumbnails() {
        rvSelectedThumbnails.setLayoutManager(
                new LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        );
        thumbnailAdapter = new SelectedImageAdapter(this);
        rvSelectedThumbnails.setAdapter(thumbnailAdapter);
    }

    private void setupListeners() {
        btnCamera.setOnClickListener(v -> onCameraClicked());
        btnGallery.setOnClickListener(v -> galleryLauncher.launch("image/*"));
        btnAnalyze.setOnClickListener(v -> uploadAndAnalyzeImages());
        btnShareDoctor.setOnClickListener(v -> exportAndSharePdf());

        btnShortcutMeds.setOnClickListener(v -> navigateToTab(R.id.medsFragment));
        btnShortcutAlerts.setOnClickListener(v -> navigateToTab(R.id.alertsFragment));
        btnShortcutSchedule.setOnClickListener(v -> navigateToTab(R.id.scheduleFragment));

        btnListenSummary.setOnClickListener(v -> {
            if (latestAnalysis == null || latestAnalysis.medications == null
                    || latestAnalysis.medications.isEmpty()) {
                showRetrySnackbar(getString(R.string.tts_nothing_to_read));
                return;
            }
            if (speechHelper != null) {
                speechHelper.speakSummary(latestAnalysis);
            }
        });
        btnStopSpeech.setOnClickListener(v -> {
            if (speechHelper != null) {
                speechHelper.stop();
            }
        });
    }

    private void exportAndSharePdf() {
        if (latestAnalysis == null || latestAnalysis.medications == null || latestAnalysis.medications.isEmpty()) {
            showRetrySnackbar(getString(R.string.tts_nothing_to_read));
            return;
        }

        PatientProfile profile = new PatientProfilePrefs(requireContext()).load();
        if (!profile.isEmpty()) {
            latestAnalysis.patientProfile = profile;
        } else {
            latestAnalysis.patientProfile = null;
        }

        Toast.makeText(requireContext(), R.string.msg_exporting_pdf, Toast.LENGTH_SHORT).show();

        MedGuardApi api = RetrofitClient.getApi();
        api.exportPdf(latestAnalysis).enqueue(new Callback<ResponseBody>() {
            @Override
            public void onResponse(@NonNull Call<ResponseBody> call, @NonNull Response<ResponseBody> response) {
                if (!isAdded()) return;
                if (response.isSuccessful() && response.body() != null) {
                    ResponseBody body = response.body();
                    ioExecutor.execute(() -> {
                        try {
                            File pdfFile = new File(requireContext().getCacheDir(), "rapport_medguard.pdf");
                            try (InputStream inputStream = body.byteStream();
                                 java.io.FileOutputStream outputStream = new java.io.FileOutputStream(pdfFile)) {
                                byte[] buffer = new byte[8192];
                                int read;
                                while ((read = inputStream.read(buffer)) != -1) {
                                    outputStream.write(buffer, 0, read);
                                }
                                outputStream.flush();
                            }

                            requireActivity().runOnUiThread(() -> {
                                if (!isAdded()) return;
                                try {
                                    Uri pdfUri = FileProvider.getUriForFile(
                                            requireContext(),
                                            requireContext().getPackageName() + ".fileprovider",
                                            pdfFile
                                    );
                                    Intent shareIntent = new Intent(Intent.ACTION_SEND);
                                    shareIntent.setType("application/pdf");
                                    shareIntent.putExtra(Intent.EXTRA_STREAM, pdfUri);
                                    shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                    Intent chooser = Intent.createChooser(shareIntent, getString(R.string.share_pdf_chooser_title));
                                    startActivity(chooser);
                                } catch (Exception e) {
                                    showRetrySnackbar(getString(R.string.error_export_pdf, e.getMessage()));
                                }
                            });
                        } catch (IOException e) {
                            requireActivity().runOnUiThread(() -> {
                                if (!isAdded()) return;
                                showRetrySnackbar(getString(R.string.error_export_pdf, e.getMessage()));
                            });
                        }
                    });
                } else {
                    String detail = extractHttpErrorMessage(response.errorBody());
                    showRetrySnackbar(getString(R.string.error_export_pdf, detail));
                }
            }

            @Override
            public void onFailure(@NonNull Call<ResponseBody> call, @NonNull Throwable t) {
                if (!isAdded()) return;
                String message;
                if (t instanceof ConnectException) {
                    message = getString(R.string.error_server_unreachable, MedGuardApi.BASE_URL);
                } else if (t instanceof SocketTimeoutException) {
                    message = getString(R.string.error_timeout_analyze);
                } else {
                    String detail = t.getMessage() != null ? t.getMessage() : getString(R.string.error_unknown);
                    message = getString(R.string.error_network_generic, detail);
                }
                showRetrySnackbar(message);
            }
        });
    }

    private void navigateToTab(int destinationId) {
        if (!isAdded()) return;
        BottomNavigationView bottomNav = requireActivity().findViewById(R.id.bottom_navigation);
        if (bottomNav != null) {
            bottomNav.setSelectedItemId(destinationId);
        } else if (getView() != null) {
            Navigation.findNavController(getView()).navigate(destinationId);
        }
    }

    private void onCameraClicked() {
        if (ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            launchCameraCapture();
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    private void launchCameraCapture() {
        Context ctx = requireContext();
        try {
            File scansDir = new File(ctx.getCacheDir(), "scans");
            if (!scansDir.exists() && !scansDir.mkdirs()) {
                showRetrySnackbar(getString(R.string.error_camera_folder));
                return;
            }
            File photoFile = new File(scansDir, "scan_" + System.currentTimeMillis() + ".jpg");
            pendingCameraUri = FileProvider.getUriForFile(
                    ctx,
                    ctx.getPackageName() + ".fileprovider",
                    photoFile
            );
            cameraLauncher.launch(pendingCameraUri);
        } catch (Exception e) {
            showRetrySnackbar(getString(R.string.error_camera_generic, e.getMessage()));
        }
    }

    @Override
    public void onRemovePhoto(int position) {
        if (position >= 0 && position < selectedImageUris.size()) {
            selectedImageUris.remove(position);
            updateSelectedImagesUi();
        }
    }

    private void updateSelectedImagesUi() {
        if (tvSelectedCount == null || btnAnalyze == null || !isAdded()) {
            return;
        }
        int count = selectedImageUris.size();
        thumbnailAdapter.setItems(selectedImageUris);

        if (count == 0) {
            tvSelectedCount.setText(R.string.no_images_selected);
            rvSelectedThumbnails.setVisibility(View.GONE);
            btnAnalyze.setEnabled(false);
        } else {
            tvSelectedCount.setText(getString(R.string.photos_ready_count, count));
            rvSelectedThumbnails.setVisibility(View.VISIBLE);
            btnAnalyze.setEnabled(!isAnalyzing);
        }
    }

    private void uploadAndAnalyzeImages() {
        if (selectedImageUris.isEmpty() || isAnalyzing) {
            return;
        }
        setLoading(true);
        List<Uri> urisCopy = new ArrayList<>(selectedImageUris);
        Context appContext = requireContext().getApplicationContext();

        ioExecutor.execute(() -> {
            List<MultipartBody.Part> parts = new ArrayList<>();
            for (int i = 0; i < urisCopy.size(); i++) {
                Uri uri = urisCopy.get(i);
                try {
                    byte[] bytes = readBytesFromUri(appContext, uri);
                    String mime = appContext.getContentResolver().getType(uri);
                    MediaType mediaType = MediaType.parse(mime != null ? mime : "image/jpeg");
                    RequestBody body = RequestBody.create(bytes, mediaType);
                    parts.add(MultipartBody.Part.createFormData("files", "scan_" + i + ".jpg", body));
                } catch (IOException e) {
                    if (isAdded()) {
                        requireActivity().runOnUiThread(() -> {
                            if (!isAdded()) return;
                            setLoading(false);
                            showRetrySnackbar(getString(R.string.error_image_read, e.getMessage()));
                        });
                    }
                    return;
                }
            }

            if (isAdded()) {
                requireActivity().runOnUiThread(() -> {
                    if (isAdded()) {
                        executeAnalyzeCall(parts);
                    }
                });
            }
        });
    }

    private void executeAnalyzeCall(List<MultipartBody.Part> parts) {
        PatientProfilePrefs profilePrefs = new PatientProfilePrefs(requireContext());
        PatientProfile profile = profilePrefs.load();
        RequestBody profileBody = profilePrefs.toMultipartBody(profile);

        RetrofitClient.getApi().analyzeImages(parts, profileBody).enqueue(new Callback<>() {
            @Override
            public void onResponse(
                    @NonNull Call<AnalysisResponse> call,
                    @NonNull Response<AnalysisResponse> response
            ) {
                if (!isAdded()) return;
                setLoading(false);
                if (response.isSuccessful() && response.body() != null) {
                    AnalysisResponse body = response.body();
                    boolean noMedsFound = "no_medications_found".equalsIgnoreCase(body.status)
                            || body.medications == null
                            || body.medications.isEmpty();

                    if (noMedsFound) {
                        showRetrySnackbar(getString(R.string.error_no_meds_detected));
                    } else {
                        analysisViewModel.setAnalysisResponse(body);
                        selectedImageUris.clear();
                        updateSelectedImagesUi();
                    }
                } else {
                    String detail = extractHttpErrorMessage(response.errorBody());
                    showRetrySnackbar(getString(R.string.error_server_code, response.code(), detail));
                }
            }

            @Override
            public void onFailure(@NonNull Call<AnalysisResponse> call, @NonNull Throwable t) {
                if (!isAdded()) return;
                setLoading(false);
                showNetworkSnackbar(t);
            }
        });
    }

    private void animateHomeEntrance(View root) {
        View resultCard = cardEmptyState.getVisibility() == View.VISIBLE ? cardEmptyState : cardSummary;
        View[] targets = {root.findViewById(R.id.tvGreeting), root.findViewById(R.id.cardScan), resultCard};
        for (int i = 0; i < targets.length; i++) {
            View target = targets[i];
            if (target == null) continue;
            target.setAlpha(0f);
            target.setTranslationY(22f);
            target.animate().alpha(1f).translationY(0f).setStartDelay(i * 90L).setDuration(360L)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    private void attachPressFeedback(View target) {
        target.setOnTouchListener((view, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90L).start();
            } else if (event.getAction() == MotionEvent.ACTION_UP || event.getAction() == MotionEvent.ACTION_CANCEL) {
                view.animate().scaleX(1f).scaleY(1f).setDuration(120L).start();
            }
            return false;
        });
    }

    private void showEmptyState() {
        cardEmptyState.setVisibility(View.VISIBLE);
        cardSummary.setVisibility(View.GONE);
    }

    private void renderSummary(AnalysisResponse data) {
        Context ctx = requireContext();
        cardEmptyState.setVisibility(View.GONE);
        cardSummary.setVisibility(View.VISIBLE);

        int score = Math.max(0, Math.min(100, data.safetyScore));
        if (scoreAnimator != null) scoreAnimator.cancel();
        scoreAnimator = ValueAnimator.ofInt(0, score);
        scoreAnimator.setDuration(900L);
        scoreAnimator.setInterpolator(new DecelerateInterpolator());
        scoreAnimator.addUpdateListener(animation -> {
            int animatedScore = (Integer) animation.getAnimatedValue();
            gaugeSafetyScore.setProgressCompat(animatedScore, false);
            tvSafetyScoreValue.setText(String.valueOf(animatedScore));
        });
        scoreAnimator.start();
        tvSafetySummary.setText(data.summary != null ? data.summary : "");

        int colorRes;
        int textColorRes;
        int bgColorRes;
        int levelRes;
        if ("DANGER".equalsIgnoreCase(data.safetyLevel) || score < 50) {
            colorRes = R.color.mg_danger;
            textColorRes = R.color.mg_danger;
            bgColorRes = R.color.mg_danger_bg;
            levelRes = R.string.safety_level_danger;
        } else if ("CAUTION".equalsIgnoreCase(data.safetyLevel) || score < 80) {
            colorRes = R.color.mg_warning;
            textColorRes = R.color.mg_warning_text;
            bgColorRes = R.color.mg_warning_bg;
            levelRes = R.string.safety_level_caution;
        } else {
            colorRes = R.color.mg_safe;
            textColorRes = R.color.mg_safe;
            bgColorRes = R.color.mg_safe_bg;
            levelRes = R.string.safety_level_safe;
        }

        gaugeSafetyScore.setIndicatorColor(ContextCompat.getColor(ctx, colorRes));
        chipSafetyLevel.setText(levelRes);
        chipSafetyLevel.setTextColor(ContextCompat.getColor(ctx, textColorRes));
        chipSafetyLevel.setChipBackgroundColor(
                ColorStateList.valueOf(ContextCompat.getColor(ctx, bgColorRes)));

        int medsCount = data.medications != null ? data.medications.size() : 0;
        int alertsCount = data.alerts != null ? data.alerts.size() : 0;
        int scheduleCount = data.schedule != null ? data.schedule.size() : 0;

        btnShortcutMeds.setText(getString(R.string.shortcut_count_format, getString(R.string.nav_meds), medsCount));
        btnShortcutAlerts.setText(getString(R.string.shortcut_count_format, getString(R.string.nav_alerts), alertsCount));
        btnShortcutSchedule.setText(getString(R.string.shortcut_count_format, getString(R.string.nav_schedule), scheduleCount));
    }

    private void showNetworkSnackbar(Throwable t) {
        String message;
        if (t instanceof ConnectException) {
            message = getString(R.string.error_server_unreachable, MedGuardApi.BASE_URL);
        } else if (t instanceof SocketTimeoutException) {
            message = getString(R.string.error_timeout_analyze);
        } else {
            String detail = t.getMessage() != null ? t.getMessage() : getString(R.string.error_unknown);
            message = getString(R.string.error_network_generic, detail);
        }
        showRetrySnackbar(message);
    }

    private void showRetrySnackbar(String message) {
        View root = getView();
        if (root == null || !isAdded()) {
            return;
        }
        Snackbar snackbar = Snackbar.make(root, message, Snackbar.LENGTH_LONG);
        View bottomNav = requireActivity().findViewById(R.id.bottom_navigation);
        if (bottomNav != null) {
            snackbar.setAnchorView(bottomNav);
        }
        if (!selectedImageUris.isEmpty()) {
            snackbar.setAction(R.string.action_retry, v -> uploadAndAnalyzeImages());
        }
        snackbar.show();
    }

    private String extractHttpErrorMessage(ResponseBody errorBody) {
        if (errorBody == null) {
            return getString(R.string.error_unexpected_server);
        }
        try {
            String raw = errorBody.string();
            JSONObject obj = new JSONObject(raw);
            if (obj.has("detail")) {
                return obj.getString("detail");
            }
            return raw;
        } catch (Exception e) {
            return getString(R.string.error_unreadable_server);
        }
    }

    private void setLoading(boolean loading) {
        isAnalyzing = loading;
        if (layoutLoading != null) {
            layoutLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
        }
        if (btnCamera != null) {
            btnCamera.setEnabled(!loading);
        }
        if (btnGallery != null) {
            btnGallery.setEnabled(!loading);
        }
        if (btnAnalyze != null) {
            btnAnalyze.setEnabled(!loading && !selectedImageUris.isEmpty());
        }
        if (thumbnailAdapter != null) {
            thumbnailAdapter.setInteractionsEnabled(!loading);
        }
    }

    private byte[] readBytesFromUri(Context appContext, Uri uri) throws IOException {
        try (InputStream is = appContext.getContentResolver().openInputStream(uri);
             ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
            if (is == null) {
                throw new IOException("Flux image introuvable");
            }
            byte[] chunk = new byte[8192];
            int read;
            while ((read = is.read(chunk)) != -1) {
                buffer.write(chunk, 0, read);
            }
            return buffer.toByteArray();
        }
    }

    @Override
    public void onStop() {
        super.onStop();
        if (speechHelper != null) {
            speechHelper.stop();
        }
    }

    @Override
    public void onDestroyView() {
        if (scoreAnimator != null) {
            scoreAnimator.cancel();
            scoreAnimator = null;
        }
        super.onDestroyView();
        if (speechHelper != null) {
            speechHelper.shutdown();
            speechHelper = null;
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        ioExecutor.shutdown();
    }
}
