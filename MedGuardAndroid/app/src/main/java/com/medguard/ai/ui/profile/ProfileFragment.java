package com.medguard.ai.ui.profile;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.medguard.ai.R;
import com.medguard.ai.auth.AuthRepository;
import com.medguard.ai.auth.LoginActivity;
import com.medguard.ai.data.PatientProfilePrefs;
import com.medguard.ai.model.AnalysisResponse;
import com.medguard.ai.model.AnalysisResponse.RecheckRequest;
import com.medguard.ai.model.PatientProfile;
import com.medguard.ai.network.RetrofitClient;
import com.medguard.ai.notifications.AlarmScheduler;
import com.medguard.ai.viewmodel.AnalysisViewModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/**
 * Onglet Profil : affiche l'identité du patient, le profil médical (allergies, grossesse,
 * insuffisance rénale), paramètres de notifications, À propos, avertissement et déconnexion.
 */
public class ProfileFragment extends Fragment {

    private static final String ALLERGY_PENICILLIN = "Penicillin";
    private static final String ALLERGY_ASPIRIN = "Aspirin";
    private static final String ALLERGY_NSAID = "NSAIDs";

    private AuthRepository authRepository;
    private PatientProfilePrefs profilePrefs;
    private AnalysisViewModel analysisViewModel;

    private TextView tvNotificationsStatus;
    private MaterialCheckBox cbPenicillin;
    private MaterialCheckBox cbAspirin;
    private MaterialCheckBox cbNsaid;
    private MaterialCheckBox cbPregnant;
    private MaterialCheckBox cbRenal;
    private TextInputEditText etOtherAllergies;

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        return inflater.inflate(R.layout.fragment_profile, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        authRepository = new AuthRepository(requireContext());
        profilePrefs = new PatientProfilePrefs(requireContext());
        analysisViewModel = new ViewModelProvider(requireActivity()).get(AnalysisViewModel.class);

        TextView tvInitials = view.findViewById(R.id.tvProfileInitials);
        TextView tvName = view.findViewById(R.id.tvProfileName);
        TextView tvEmail = view.findViewById(R.id.tvProfileEmail);
        tvNotificationsStatus = view.findViewById(R.id.tvNotificationsStatus);

        cbPenicillin = view.findViewById(R.id.cbAllergyPenicillin);
        cbAspirin = view.findViewById(R.id.cbAllergyAspirin);
        cbNsaid = view.findViewById(R.id.cbAllergyNsaid);
        cbPregnant = view.findViewById(R.id.cbPregnant);
        cbRenal = view.findViewById(R.id.cbRenalInsufficiency);
        etOtherAllergies = view.findViewById(R.id.etOtherAllergies);

        tvInitials.setText(authRepository.getInitials());
        tvName.setText(authRepository.getCurrentDisplayName());
        if (authRepository.isGuest()) {
            tvEmail.setText(R.string.profile_guest_subtitle);
        } else {
            String email = authRepository.getCurrentEmail();
            tvEmail.setText(email != null ? email : "");
        }

        bindMedicalProfile(profilePrefs.load());
        updateNotificationsSummary();

        view.findViewById(R.id.btnSaveMedicalProfile).setOnClickListener(v -> saveMedicalProfile());
        view.findViewById(R.id.rowNotifications).setOnClickListener(v -> openNotificationSettings());
        view.findViewById(R.id.rowAbout).setOnClickListener(v -> showAboutDialog());
        view.findViewById(R.id.btnLogout).setOnClickListener(v -> logoutAndReturnToLogin());
    }

    @Override
    public void onResume() {
        super.onResume();
        if (tvNotificationsStatus != null) {
            updateNotificationsSummary();
        }
    }

    private void bindMedicalProfile(PatientProfile profile) {
        cbPregnant.setChecked(profile.isPregnant);
        cbRenal.setChecked(profile.renalInsufficiency);

        boolean hasPenicillin = false;
        boolean hasAspirin = false;
        boolean hasNsaid = false;
        List<String> others = new ArrayList<>();

        if (profile.allergies != null) {
            for (String item : profile.allergies) {
                String lower = item.trim().toLowerCase(Locale.ROOT);
                if (lower.equals("penicillin") || lower.equals("pénicilline") || lower.equals("penicilline")) {
                    hasPenicillin = true;
                } else if (lower.equals("aspirin") || lower.equals("aspirine")) {
                    hasAspirin = true;
                } else if (lower.equals("nsaids") || lower.equals("ains") || lower.equals("nsaid")) {
                    hasNsaid = true;
                } else if (!item.trim().isEmpty()) {
                    others.add(item.trim());
                }
            }
        }

        cbPenicillin.setChecked(hasPenicillin);
        cbAspirin.setChecked(hasAspirin);
        cbNsaid.setChecked(hasNsaid);
        etOtherAllergies.setText(String.join(", ", others));
    }

    private void saveMedicalProfile() {
        List<String> allergies = new ArrayList<>();
        if (cbPenicillin.isChecked()) {
            allergies.add(ALLERGY_PENICILLIN);
        }
        if (cbAspirin.isChecked()) {
            allergies.add(ALLERGY_ASPIRIN);
        }
        if (cbNsaid.isChecked()) {
            allergies.add(ALLERGY_NSAID);
        }

        String rawOther = etOtherAllergies.getText() != null
                ? etOtherAllergies.getText().toString()
                : "";
        for (String token : rawOther.split("[,;]+")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) {
                allergies.add(trimmed);
            }
        }

        PatientProfile updated = new PatientProfile(
                allergies,
                cbPregnant.isChecked(),
                cbRenal.isChecked()
        );
        profilePrefs.save(updated);

        AnalysisResponse current = analysisViewModel.getAnalysisResponse().getValue();
        if (current == null || current.medications == null || current.medications.isEmpty()) {
            showSnackbar(getString(R.string.msg_medical_profile_saved));
            return;
        }

        // Réévalue immédiatement le traitement actif avec le nouveau profil patient
        RetrofitClient.getApi().recheckMedications(new RecheckRequest(current.medications, updated))
                .enqueue(new Callback<>() {
                    @Override
                    public void onResponse(
                            @NonNull Call<AnalysisResponse> call,
                            @NonNull Response<AnalysisResponse> response
                    ) {
                        if (!isAdded()) return;
                        if (response.isSuccessful() && response.body() != null) {
                            analysisViewModel.setAnalysisResponse(response.body());
                            showSnackbar(getString(R.string.msg_medical_profile_rechecked));
                        } else {
                            showSnackbar(getString(R.string.msg_medical_profile_saved));
                        }
                    }

                    @Override
                    public void onFailure(@NonNull Call<AnalysisResponse> call, @NonNull Throwable t) {
                        if (isAdded()) {
                            showSnackbar(getString(R.string.msg_medical_profile_saved));
                        }
                    }
                });
    }

    private void showSnackbar(String message) {
        View root = getView();
        if (root == null || !isAdded()) return;
        Snackbar snackbar = Snackbar.make(root, message, Snackbar.LENGTH_SHORT);
        View bottomNav = requireActivity().findViewById(R.id.bottom_navigation);
        if (bottomNav != null) {
            snackbar.setAnchorView(bottomNav);
        }
        snackbar.show();
    }

    private void updateNotificationsSummary() {
        Context ctx = requireContext();
        boolean permGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
        boolean alarmsActive = AlarmScheduler.isRemindersEnabled(ctx);

        if (!permGranted) {
            tvNotificationsStatus.setText(R.string.profile_notifications_perm_off);
        } else if (alarmsActive) {
            tvNotificationsStatus.setText(R.string.profile_notifications_active);
        } else {
            tvNotificationsStatus.setText(R.string.profile_notifications_ready);
        }
    }

    private void openNotificationSettings() {
        Context ctx = requireContext();
        Intent intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.getPackageName());
        startActivity(intent);
    }

    private void showAboutDialog() {
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.profile_about_dialog_title)
                .setMessage(R.string.profile_about_dialog_message)
                .setPositiveButton(R.string.btn_close, null)
                .show();
    }

    private void logoutAndReturnToLogin() {
        // Drop this Activity's visible account state before the session changes.
        if (analysisViewModel != null) analysisViewModel.clearInMemory();
        AlarmScheduler.disableReminders(requireContext());
        authRepository.logout();
        Intent intent = new Intent(requireContext(), LoginActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        if (getActivity() != null) {
            getActivity().finish();
        }
    }
}
