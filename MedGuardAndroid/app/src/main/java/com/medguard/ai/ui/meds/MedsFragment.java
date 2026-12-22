package com.medguard.ai.ui.meds;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.medguard.ai.R;
import com.medguard.ai.data.PatientProfilePrefs;
import com.medguard.ai.model.AnalysisResponse;
import com.medguard.ai.model.AnalysisResponse.DetectedMedication;
import com.medguard.ai.model.AnalysisResponse.RecheckRequest;
import com.medguard.ai.model.PatientProfile;
import com.medguard.ai.network.MedGuardApi;
import com.medguard.ai.network.RetrofitClient;
import com.medguard.ai.ui.MedicationAdapter;
import com.medguard.ai.viewmodel.AnalysisViewModel;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Onglet Médicaments : affiche les médicaments détectés et permet de les modifier/supprimer/ajouter
 * en recalculant les alertes et le planning via /api/recheck.
 */
public class MedsFragment extends Fragment implements MedicationAdapter.OnMedicationActionListener {

    private static final String[] DOSAGE_UNITS = {"mg", "g", "mcg", "ml", "ui"};

    private AnalysisViewModel analysisViewModel;
    private MedicationAdapter medicationAdapter;
    private RecyclerView rvMedications;
    private MaterialCardView cardEmptyMeds;
    private LinearProgressIndicator progressRecheck;

    private List<DetectedMedication> lastPendingRecheck;

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        return inflater.inflate(R.layout.fragment_meds, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        analysisViewModel = new ViewModelProvider(requireActivity()).get(AnalysisViewModel.class);

        rvMedications = view.findViewById(R.id.rvMedications);
        cardEmptyMeds = view.findViewById(R.id.cardEmptyMeds);
        progressRecheck = view.findViewById(R.id.progressRecheck);

        rvMedications.setLayoutManager(new LinearLayoutManager(requireContext()));
        medicationAdapter = new MedicationAdapter(this);
        rvMedications.setAdapter(medicationAdapter);

        view.findViewById(R.id.btnAddMedication).setOnClickListener(v -> showMedicationEditorDialog(-1, null));
        view.findViewById(R.id.btnGoToHome).setOnClickListener(v -> navigateToHome());

        analysisViewModel.getAnalysisResponse().observe(getViewLifecycleOwner(), data -> {
            if (data == null || data.medications == null || data.medications.isEmpty()) {
                medicationAdapter.setItems(new ArrayList<>());
                rvMedications.setVisibility(View.GONE);
                cardEmptyMeds.setVisibility(View.VISIBLE);
            } else {
                cardEmptyMeds.setVisibility(View.GONE);
                rvMedications.setVisibility(View.VISIBLE);
                medicationAdapter.setItems(data.medications);
            }
        });
    }

    private void navigateToHome() {
        if (!isAdded()) return;
        BottomNavigationView bottomNav = requireActivity().findViewById(R.id.bottom_navigation);
        if (bottomNav != null) {
            bottomNav.setSelectedItemId(R.id.homeFragment);
        } else if (getView() != null) {
            Navigation.findNavController(getView()).navigate(R.id.homeFragment);
        }
    }

    @Override
    public void onEditMedication(int position, DetectedMedication medication) {
        showMedicationEditorDialog(position, medication);
    }

    @Override
    public void onDeleteMedication(int position) {
        List<DetectedMedication> current = medicationAdapter.getItems();
        if (position >= 0 && position < current.size()) {
            current.remove(position);
            triggerRecheck(current);
        }
    }

    private void showMedicationEditorDialog(int editIndex, @Nullable DetectedMedication existing) {
        Context ctx = requireContext();
        View dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_edit_medication, null);
        TextInputEditText etName = dialogView.findViewById(R.id.etMedName);
        TextInputEditText etDosage = dialogView.findViewById(R.id.etDosageValue);
        Spinner spUnit = dialogView.findViewById(R.id.spDosageUnit);
        TextInputEditText etFreq = dialogView.findViewById(R.id.etFrequency);

        ArrayAdapter<String> unitAdapter = new ArrayAdapter<>(
                ctx, android.R.layout.simple_spinner_dropdown_item, DOSAGE_UNITS);
        spUnit.setAdapter(unitAdapter);

        if (existing != null) {
            etName.setText(existing.displayName != null && !existing.displayName.isEmpty()
                    ? existing.displayName
                    : existing.rawName);
            if (existing.dosageValue != null) {
                etDosage.setText(String.valueOf(existing.dosageValue));
            }
            if (existing.dosageUnit != null) {
                int idx = Arrays.asList(DOSAGE_UNITS).indexOf(existing.dosageUnit);
                if (idx >= 0) {
                    spUnit.setSelection(idx);
                }
            }
            etFreq.setText(String.valueOf(existing.frequencyPerDay));
        } else {
            etFreq.setText("1");
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(ctx)
                .setTitle(existing != null ? R.string.dialog_edit_med_title : R.string.dialog_add_med_title)
                .setView(dialogView)
                .setNegativeButton(R.string.btn_cancel, null)
                .setPositiveButton(R.string.btn_recalculate, (d, which) -> {
                    String name = etName.getText() != null ? etName.getText().toString().trim() : "";
                    if (name.isEmpty()) {
                        Toast.makeText(ctx, R.string.error_med_name_required, Toast.LENGTH_SHORT).show();
                        return;
                    }

                    Double dosageVal = null;
                    String dosageStr = etDosage.getText() != null ? etDosage.getText().toString().trim() : "";
                    if (!dosageStr.isEmpty()) {
                        try {
                            dosageVal = Double.parseDouble(dosageStr);
                        } catch (NumberFormatException ignored) {
                        }
                    }

                    int freq = 1;
                    String freqStr = etFreq.getText() != null ? etFreq.getText().toString().trim() : "1";
                    try {
                        freq = Math.max(1, Math.min(12, Integer.parseInt(freqStr)));
                    } catch (NumberFormatException ignored) {
                    }

                    DetectedMedication med = existing != null ? existing : new DetectedMedication();
                    if (med.id == null || med.id.isEmpty()) {
                        med.id = UUID.randomUUID().toString().substring(0, 8);
                    }
                    med.rawName = name;
                    med.canonicalDci = name.toLowerCase(Locale.ROOT).replace(" ", "_");
                    med.dosageValue = dosageVal;
                    med.dosageUnit = dosageVal != null ? (String) spUnit.getSelectedItem() : null;
                    med.dosageMg = null; // Le backend recalculera dosage_mg & daily_total_mg
                    med.frequencyPerDay = freq;

                    List<DetectedMedication> list = medicationAdapter.getItems();
                    if (editIndex >= 0 && editIndex < list.size()) {
                        list.set(editIndex, med);
                    } else {
                        list.add(med);
                    }
                    triggerRecheck(list);
                })
                .create();
        dialog.show();
    }

    private void triggerRecheck(List<DetectedMedication> updatedMeds) {
        if (updatedMeds.isEmpty()) {
            lastPendingRecheck = null;
            analysisViewModel.clearAnalysisResponse();
            return;
        }
        lastPendingRecheck = new ArrayList<>(updatedMeds);
        setLoading(true);
        PatientProfile profile = new PatientProfilePrefs(requireContext()).load();
        RetrofitClient.getApi().recheckMedications(new RecheckRequest(updatedMeds, profile))
                .enqueue(new Callback<>() {
                    @Override
                    public void onResponse(
                            @NonNull Call<AnalysisResponse> call,
                            @NonNull Response<AnalysisResponse> response
                    ) {
                        if (!isAdded()) return;
                        setLoading(false);
                        if (response.isSuccessful() && response.body() != null) {
                            lastPendingRecheck = null;
                            analysisViewModel.setAnalysisResponse(response.body());
                        } else {
                            String detail = extractHttpErrorMessage(response.errorBody());
                            showRetrySnackbar(getString(R.string.error_recheck_code, response.code(), detail));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<AnalysisResponse> call, @NonNull Throwable t) {
                        if (!isAdded()) return;
                        setLoading(false);
                        String message;
                        if (t instanceof ConnectException) {
                            message = getString(R.string.error_server_unreachable, MedGuardApi.BASE_URL);
                        } else if (t instanceof SocketTimeoutException) {
                            message = getString(R.string.error_timeout_recheck);
                        } else {
                            String detail = t.getMessage() != null ? t.getMessage() : getString(R.string.error_unknown);
                            message = getString(R.string.error_network_generic, detail);
                        }
                        showRetrySnackbar(message);
                    }
                });
    }

    private void setLoading(boolean loading) {
        if (progressRecheck != null) {
            progressRecheck.setVisibility(loading ? View.VISIBLE : View.GONE);
        }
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
        if (lastPendingRecheck != null && !lastPendingRecheck.isEmpty()) {
            snackbar.setAction(R.string.action_retry, v -> triggerRecheck(lastPendingRecheck));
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
}
