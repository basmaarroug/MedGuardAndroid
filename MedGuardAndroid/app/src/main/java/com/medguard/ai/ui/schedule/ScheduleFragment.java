package com.medguard.ai.ui.schedule;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.Navigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.snackbar.Snackbar;
import com.medguard.ai.R;
import com.medguard.ai.model.AnalysisResponse.MedicationScheduleItem;
import com.medguard.ai.notifications.AlarmScheduler;
import com.medguard.ai.ui.ScheduleAdapter;
import com.medguard.ai.viewmodel.AnalysisViewModel;
import java.util.ArrayList;
import java.util.List;

/**
 * Onglet Planning : créneaux groupés par moment (Matin, Midi, Soir, Coucher),
 * case "Pris" persistée et switch "Activer les rappels" relié à AlarmScheduler.
 */
public class ScheduleFragment extends Fragment {

    private final List<MedicationScheduleItem> currentSchedule = new ArrayList<>();
    private boolean suppressSwitchListener = false;

    private MaterialSwitch switchReminders;
    private MaterialCardView cardEmptySchedule;
    private RecyclerView rvSchedule;
    private ScheduleAdapter scheduleAdapter;

    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                if (!isAdded()) return;
                if (Boolean.TRUE.equals(granted)) {
                    enableDailyReminders();
                } else {
                    setSwitchCheckedSilently(false);
                    AlarmScheduler.disableReminders(requireContext());
                    showSnackbar(getString(R.string.msg_notification_permission_denied));
                }
            });

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        return inflater.inflate(R.layout.fragment_schedule, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        AnalysisViewModel viewModel = new ViewModelProvider(requireActivity()).get(AnalysisViewModel.class);

        switchReminders = view.findViewById(R.id.switchReminders);
        cardEmptySchedule = view.findViewById(R.id.cardEmptySchedule);
        rvSchedule = view.findViewById(R.id.rvSchedule);

        rvSchedule.setLayoutManager(new LinearLayoutManager(requireContext()));
        scheduleAdapter = new ScheduleAdapter(requireContext());
        rvSchedule.setAdapter(scheduleAdapter);

        view.findViewById(R.id.btnGoToHome).setOnClickListener(v -> navigateToHome());

        setSwitchCheckedSilently(AlarmScheduler.isRemindersEnabled(requireContext()));
        switchReminders.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressSwitchListener) {
                return;
            }
            if (isChecked) {
                onEnableRemindersRequested();
            } else {
                AlarmScheduler.disableReminders(requireContext());
                showSnackbar(getString(R.string.msg_reminders_disabled));
            }
        });

        viewModel.getAnalysisResponse().observe(getViewLifecycleOwner(), data -> {
            currentSchedule.clear();
            if (data != null && data.schedule != null && !data.schedule.isEmpty()) {
                currentSchedule.addAll(data.schedule);
                cardEmptySchedule.setVisibility(View.GONE);
                rvSchedule.setVisibility(View.VISIBLE);
                switchReminders.setEnabled(true);
                scheduleAdapter.setSchedule(currentSchedule);

                if (AlarmScheduler.isRemindersEnabled(requireContext()) && hasNotificationPermission()) {
                    AlarmScheduler.scheduleAll(requireContext(), currentSchedule);
                }
            } else {
                scheduleAdapter.setSchedule(new ArrayList<>());
                rvSchedule.setVisibility(View.GONE);
                cardEmptySchedule.setVisibility(View.VISIBLE);
                switchReminders.setEnabled(false);
                setSwitchCheckedSilently(false);
            }
        });
    }

    private boolean hasNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return true;
        }
        return ContextCompat.checkSelfPermission(
                requireContext(), Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    private void onEnableRemindersRequested() {
        if (currentSchedule.isEmpty()) {
            setSwitchCheckedSilently(false);
            showSnackbar(getString(R.string.msg_no_schedule_to_program));
            return;
        }
        if (!hasNotificationPermission()) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            return;
        }
        enableDailyReminders();
    }

    private void enableDailyReminders() {
        Context ctx = requireContext();
        int count = AlarmScheduler.scheduleAll(ctx, currentSchedule);
        setSwitchCheckedSilently(count > 0);
        showSnackbar(getString(R.string.msg_reminders_enabled_count, count));
    }

    private void setSwitchCheckedSilently(boolean checked) {
        suppressSwitchListener = true;
        switchReminders.setChecked(checked);
        suppressSwitchListener = false;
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
}
