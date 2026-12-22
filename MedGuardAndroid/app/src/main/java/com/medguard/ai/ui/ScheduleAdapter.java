package com.medguard.ai.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.medguard.ai.R;
import com.medguard.ai.model.AnalysisResponse.MedicationScheduleItem;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Adapter groupant le planning par moment de la journée (Matin, Midi, Soir, Coucher)
 * avec case "Pris" persistée localement par date.
 */
public class ScheduleAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int VIEW_TYPE_HEADER = 0;
    private static final int VIEW_TYPE_ITEM = 1;

    private static final String PREFS_TAKEN = "medguard_taken_prefs";

    private enum Moment {
        MATIN(R.string.moment_matin, R.drawable.ic_moment_matin),
        MIDI(R.string.moment_midi, R.drawable.ic_moment_midi),
        SOIR(R.string.moment_soir, R.drawable.ic_moment_soir),
        COUCHER(R.string.moment_coucher, R.drawable.ic_moment_coucher);

        final int labelRes;
        final int iconRes;

        Moment(int labelRes, int iconRes) {
            this.labelRes = labelRes;
            this.iconRes = iconRes;
        }
    }

    private static class Row {
        final int viewType;
        final Moment moment;
        final MedicationScheduleItem item;

        Row(Moment moment) {
            this.viewType = VIEW_TYPE_HEADER;
            this.moment = moment;
            this.item = null;
        }

        Row(MedicationScheduleItem item) {
            this.viewType = VIEW_TYPE_ITEM;
            this.moment = null;
            this.item = item;
        }
    }

    private final List<Row> rows = new ArrayList<>();
    private final SharedPreferences takenPrefs;
    private int lastAnimatedPosition = -1;

    public ScheduleAdapter(@NonNull Context context) {
        String userId = new com.medguard.ai.auth.AuthRepository(context).getCurrentUserId();
        this.takenPrefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_TAKEN + "_" + userId, Context.MODE_PRIVATE);
    }

    public void setSchedule(List<MedicationScheduleItem> newItems) {
        rows.clear();
        if (newItems != null && !newItems.isEmpty()) {
            List<MedicationScheduleItem> sorted = new ArrayList<>(newItems);
            sorted.sort((a, b) -> {
                String ta = a.scheduledTime != null ? a.scheduledTime : "99:99";
                String tb = b.scheduledTime != null ? b.scheduledTime : "99:99";
                int cmp = ta.compareTo(tb);
                if (cmp != 0) return cmp;
                String na = a.medicationName != null ? a.medicationName : "";
                String nb = b.medicationName != null ? b.medicationName : "";
                return na.compareToIgnoreCase(nb);
            });

            Map<Moment, List<MedicationScheduleItem>> grouped = new LinkedHashMap<>();
            for (Moment m : Moment.values()) {
                grouped.put(m, new ArrayList<>());
            }
            for (MedicationScheduleItem item : sorted) {
                Moment m = classifyMoment(item.scheduledTime);
                grouped.get(m).add(item);
            }

            for (Map.Entry<Moment, List<MedicationScheduleItem>> entry : grouped.entrySet()) {
                if (!entry.getValue().isEmpty()) {
                    rows.add(new Row(entry.getKey()));
                    for (MedicationScheduleItem item : entry.getValue()) {
                        rows.add(new Row(item));
                    }
                }
            }
        }
        lastAnimatedPosition = -1;
        notifyDataSetChanged();
    }

    private static Moment classifyMoment(String hhmm) {
        if (hhmm == null || !hhmm.contains(":")) {
            return Moment.MATIN;
        }
        try {
            String[] parts = hhmm.split(":");
            int hour = Integer.parseInt(parts[0].trim());
            int min = Integer.parseInt(parts[1].trim());
            int totalMins = hour * 60 + min;

            if (totalMins >= 5 * 60 && totalMins < 12 * 60) {
                return Moment.MATIN;
            } else if (totalMins >= 12 * 60 && totalMins < 17 * 60) {
                return Moment.MIDI;
            } else if (totalMins >= 17 * 60 && totalMins < 21 * 60 + 30) {
                return Moment.SOIR;
            } else {
                return Moment.COUCHER;
            }
        } catch (NumberFormatException e) {
            return Moment.MATIN;
        }
    }

    private String takenKey(MedicationScheduleItem item) {
        String today = LocalDate.now().toString();
        String id = item.medicationId != null ? item.medicationId : item.canonicalDci;
        String time = item.scheduledTime != null ? item.scheduledTime : "00:00";
        return "taken_" + today + "_" + id + "_" + time;
    }

    @Override
    public int getItemViewType(int position) {
        return rows.get(position).viewType;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == VIEW_TYPE_HEADER) {
            View v = inflater.inflate(R.layout.item_schedule_header, parent, false);
            return new HeaderViewHolder(v);
        }
        View v = inflater.inflate(R.layout.item_schedule, parent, false);
        return new ScheduleViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Row row = rows.get(position);
        if (holder instanceof HeaderViewHolder && row.moment != null) {
            HeaderViewHolder h = (HeaderViewHolder) holder;
            h.tvTitle.setText(row.moment.labelRes);
            h.ivIcon.setImageResource(row.moment.iconRes);
            animateRow(h.itemView, position, 1.0f);
            return;
        }

        if (holder instanceof ScheduleViewHolder && row.item != null) {
            ScheduleViewHolder h = (ScheduleViewHolder) holder;
            MedicationScheduleItem item = row.item;
            h.tvTime.setText(item.scheduledTime != null ? item.scheduledTime : "--:--");
            h.tvMedName.setText(item.medicationName != null ? item.medicationName : item.canonicalDci);
            h.tvDosage.setText(item.dosage != null ? item.dosage : "");

            if (item.wasShifted) {
                h.tvShiftedBadge.setVisibility(View.VISIBLE);
                h.tvReason.setVisibility(View.VISIBLE);
                h.tvReason.setText(item.shiftReason);
            } else {
                h.tvShiftedBadge.setVisibility(View.GONE);
                h.tvReason.setVisibility(View.GONE);
            }

            if (item.instructions != null && !item.instructions.isEmpty()) {
                h.tvInstructions.setVisibility(View.VISIBLE);
                h.tvInstructions.setText(item.instructions);
            } else {
                h.tvInstructions.setVisibility(View.GONE);
            }

            String key = takenKey(item);
            boolean isTaken = takenPrefs.getBoolean(key, false);

            h.cbTaken.setOnCheckedChangeListener(null);
            h.cbTaken.setChecked(isTaken);

            float targetAlpha = isTaken ? 0.72f : 1.0f;
            animateRow(h.itemView, position, targetAlpha);

            h.cbTaken.setOnCheckedChangeListener((buttonView, checked) -> {
                takenPrefs.edit().putBoolean(key, checked).apply();
                h.cardRoot.setAlpha(checked ? 0.72f : 1.0f);
            });
        }
    }

    private void animateRow(View itemView, int position, float targetAlpha) {
        if (position > lastAnimatedPosition) {
            itemView.setAlpha(0f);
            itemView.animate().alpha(targetAlpha).setDuration(200).start();
            lastAnimatedPosition = position;
        } else {
            itemView.setAlpha(targetAlpha);
        }
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    static class HeaderViewHolder extends RecyclerView.ViewHolder {
        final ImageView ivIcon;
        final TextView tvTitle;

        HeaderViewHolder(@NonNull View itemView) {
            super(itemView);
            ivIcon = itemView.findViewById(R.id.ivMomentIcon);
            tvTitle = itemView.findViewById(R.id.tvMomentTitle);
        }
    }

    static class ScheduleViewHolder extends RecyclerView.ViewHolder {
        final MaterialCardView cardRoot;
        final TextView tvTime;
        final TextView tvMedName;
        final TextView tvDosage;
        final TextView tvShiftedBadge;
        final TextView tvReason;
        final TextView tvInstructions;
        final MaterialCheckBox cbTaken;

        ScheduleViewHolder(@NonNull View itemView) {
            super(itemView);
            cardRoot = itemView.findViewById(R.id.cardScheduleRoot);
            tvTime = itemView.findViewById(R.id.tvScheduleTime);
            tvMedName = itemView.findViewById(R.id.tvScheduleMedName);
            tvDosage = itemView.findViewById(R.id.tvScheduleDosage);
            tvShiftedBadge = itemView.findViewById(R.id.tvShiftedBadge);
            tvReason = itemView.findViewById(R.id.tvScheduleReason);
            tvInstructions = itemView.findViewById(R.id.tvScheduleInstructions);
            cbTaken = itemView.findViewById(R.id.cbTaken);
        }
    }
}
