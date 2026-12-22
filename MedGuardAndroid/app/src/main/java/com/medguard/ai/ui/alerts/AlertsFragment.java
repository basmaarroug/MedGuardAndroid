package com.medguard.ai.ui.alerts;

import android.content.Context;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.progressindicator.CircularProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.medguard.ai.R;
import com.medguard.ai.accessibility.SummarySpeechHelper;
import com.medguard.ai.model.AnalysisResponse;
import com.medguard.ai.model.AnalysisResponse.InteractionAlert;
import com.medguard.ai.ui.AlertAdapter;
import com.medguard.ai.viewmodel.AnalysisViewModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Onglet Alertes : affiche la jauge de sécurité, les boutons d'accessibilité vocale,
 * les filtres de gravité et la liste des alertes.
 */
public class AlertsFragment extends Fragment {

    private final List<InteractionAlert> allAlerts = new ArrayList<>();
    private String selectedSeverityFilter = "ALL";

    @Nullable
    private AnalysisResponse latestAnalysis;
    private SummarySpeechHelper speechHelper;

    private CircularProgressIndicator gaugeSafetyScore;
    private TextView tvSafetyScoreValue;
    private Chip chipSafetyLevel;
    private TextView tvSafetySummary;
    private View layoutTtsControls;
    private MaterialButton btnListenSummary;
    private MaterialButton btnStopSpeech;
    private MaterialCardView cardEmptyAlerts;
    private RecyclerView rvAlerts;
    private AlertAdapter alertAdapter;

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        return inflater.inflate(R.layout.fragment_alerts, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        AnalysisViewModel viewModel = new ViewModelProvider(requireActivity()).get(AnalysisViewModel.class);

        gaugeSafetyScore = view.findViewById(R.id.gaugeSafetyScore);
        tvSafetyScoreValue = view.findViewById(R.id.tvSafetyScoreValue);
        chipSafetyLevel = view.findViewById(R.id.chipSafetyLevel);
        tvSafetySummary = view.findViewById(R.id.tvSafetySummary);
        layoutTtsControls = view.findViewById(R.id.layoutTtsControls);
        btnListenSummary = view.findViewById(R.id.btnListenSummary);
        btnStopSpeech = view.findViewById(R.id.btnStopSpeech);
        cardEmptyAlerts = view.findViewById(R.id.cardEmptyAlerts);
        rvAlerts = view.findViewById(R.id.rvAlerts);

        rvAlerts.setLayoutManager(new LinearLayoutManager(requireContext()));
        alertAdapter = new AlertAdapter();
        rvAlerts.setAdapter(alertAdapter);

        setupSpeechHelper();

        btnListenSummary.setOnClickListener(v -> {
            if (latestAnalysis == null || latestAnalysis.medications == null
                    || latestAnalysis.medications.isEmpty()) {
                showTtsMessage(getString(R.string.tts_nothing_to_read));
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

        ChipGroup chipGroup = view.findViewById(R.id.chipGroupSeverity);
        chipGroup.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.isEmpty()) {
                selectedSeverityFilter = "ALL";
            } else {
                int id = checkedIds.get(0);
                if (id == R.id.chipFilterHigh) {
                    selectedSeverityFilter = "HIGH";
                } else if (id == R.id.chipFilterModerate) {
                    selectedSeverityFilter = "MODERATE";
                } else if (id == R.id.chipFilterLow) {
                    selectedSeverityFilter = "LOW";
                } else {
                    selectedSeverityFilter = "ALL";
                }
            }
            applyFilter();
        });

        viewModel.getAnalysisResponse().observe(getViewLifecycleOwner(), this::renderAnalysis);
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
                            showTtsMessage(getString(R.string.tts_unavailable));
                        }
                    }
                }
        );
    }

    private void renderAnalysis(@Nullable AnalysisResponse data) {
        Context ctx = requireContext();
        latestAnalysis = data;
        allAlerts.clear();

        if (data == null || data.medications == null || data.medications.isEmpty()) {
            if (speechHelper != null) {
                speechHelper.stop();
            }
            layoutTtsControls.setVisibility(View.GONE);
            gaugeSafetyScore.setProgressCompat(0, true);
            gaugeSafetyScore.setIndicatorColor(ContextCompat.getColor(ctx, R.color.mg_surface_variant));
            tvSafetyScoreValue.setText(R.string.safety_score_placeholder);
            chipSafetyLevel.setText(R.string.safety_level_pending);
            chipSafetyLevel.setTextColor(ContextCompat.getColor(ctx, R.color.mg_text_secondary));
            chipSafetyLevel.setChipBackgroundColor(ColorStateList.valueOf(
                    ContextCompat.getColor(ctx, R.color.mg_surface_variant)));
            tvSafetySummary.setText(R.string.safety_pending_summary);
            applyFilter();
            return;
        }

        layoutTtsControls.setVisibility(View.VISIBLE);

        int score = Math.max(0, Math.min(100, data.safetyScore));
        gaugeSafetyScore.setProgressCompat(score, true);
        tvSafetyScoreValue.setText(String.valueOf(score));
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

        if (data.alerts != null) {
            allAlerts.addAll(data.alerts);
        }
        applyFilter();
    }

    private void applyFilter() {
        List<InteractionAlert> filtered = new ArrayList<>();
        for (InteractionAlert alert : allAlerts) {
            String sev = alert.severity != null ? alert.severity.toUpperCase(Locale.ROOT) : "LOW";
            if ("ALL".equals(selectedSeverityFilter) || selectedSeverityFilter.equals(sev)) {
                filtered.add(alert);
            }
        }

        alertAdapter.setAlerts(filtered);
        if (filtered.isEmpty()) {
            cardEmptyAlerts.setVisibility(View.VISIBLE);
            rvAlerts.setVisibility(View.GONE);
        } else {
            cardEmptyAlerts.setVisibility(View.GONE);
            rvAlerts.setVisibility(View.VISIBLE);
        }
    }

    private void showTtsMessage(String message) {
        View root = getView();
        if (root == null || !isAdded()) return;
        Snackbar snackbar = Snackbar.make(root, message, Snackbar.LENGTH_LONG);
        View bottomNav = requireActivity().findViewById(R.id.bottom_navigation);
        if (bottomNav != null) {
            snackbar.setAnchorView(bottomNav);
        }
        snackbar.show();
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
        super.onDestroyView();
        if (speechHelper != null) {
            speechHelper.shutdown();
            speechHelper = null;
        }
    }
}
