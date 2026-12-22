package com.medguard.ai.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.chip.Chip;
import com.medguard.ai.R;
import com.medguard.ai.model.AnalysisResponse.DetectedMedication;
import java.util.ArrayList;
import java.util.List;

/**
 * Adapter RecyclerView affichant la liste éditable des médicaments détectés.
 */
public class MedicationAdapter extends RecyclerView.Adapter<MedicationAdapter.MedViewHolder> {

    public interface OnMedicationActionListener {
        void onEditMedication(int position, DetectedMedication medication);
        void onDeleteMedication(int position);
    }

    private final List<DetectedMedication> items = new ArrayList<>();
    private final OnMedicationActionListener listener;
    private int lastAnimatedPosition = -1;

    public MedicationAdapter(OnMedicationActionListener listener) {
        this.listener = listener;
    }

    public void setItems(List<DetectedMedication> newItems) {
        items.clear();
        if (newItems != null) {
            items.addAll(newItems);
        }
        lastAnimatedPosition = -1;
        notifyDataSetChanged();
    }

    public List<DetectedMedication> getItems() {
        return new ArrayList<>(items);
    }

    @NonNull
    @Override
    public MedViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_medication, parent, false);
        return new MedViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull MedViewHolder holder, int position) {
        DetectedMedication med = items.get(position);
        Context ctx = holder.itemView.getContext();

        String nameText = (med.displayName != null && !med.displayName.isEmpty())
                ? med.displayName
                : (med.rawName != null && !med.rawName.isEmpty() ? med.rawName : med.canonicalDci);
        holder.tvName.setText(nameText);

        String dciText = (med.displayName != null && !med.displayName.isEmpty())
                ? med.displayName
                : med.canonicalDci;
        holder.tvDci.setText(ctx.getString(R.string.med_dci_format, dciText));

        String dosageStr = (med.dosageValue != null && med.dosageUnit != null)
                ? trimTrailingZero(med.dosageValue) + " " + med.dosageUnit
                : ctx.getString(R.string.med_dosage_unknown);

        List<String> momentLabels = new ArrayList<>();
        if (med.moments != null) {
            for (String moment : med.moments) {
                if ("morning".equalsIgnoreCase(moment) || "matin".equalsIgnoreCase(moment)) {
                    momentLabels.add(ctx.getString(R.string.moment_matin));
                } else if ("midday".equalsIgnoreCase(moment) || "midi".equalsIgnoreCase(moment)) {
                    momentLabels.add(ctx.getString(R.string.moment_midi));
                } else if ("evening".equalsIgnoreCase(moment) || "soir".equalsIgnoreCase(moment)) {
                    momentLabels.add(ctx.getString(R.string.moment_soir));
                } else if ("bedtime".equalsIgnoreCase(moment) || "coucher".equalsIgnoreCase(moment)) {
                    momentLabels.add(ctx.getString(R.string.moment_coucher));
                } else if (moment != null) {
                    momentLabels.add(moment);
                }
            }
        }
        String momentsStr = !momentLabels.isEmpty()
                ? " (" + String.join(", ", momentLabels) + ")"
                : "";

        holder.tvPosology.setText(ctx.getString(
                R.string.med_posology_format,
                dosageStr,
                med.frequencyPerDay,
                momentsStr
        ));

        holder.chipNeedsReview.setVisibility(med.needsReview ? View.VISIBLE : View.GONE);

        holder.btnEdit.setOnClickListener(v -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && listener != null) {
                listener.onEditMedication(pos, items.get(pos));
            }
        });

        holder.btnDelete.setOnClickListener(v -> {
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && listener != null) {
                listener.onDeleteMedication(pos);
            }
        });

        if (position > lastAnimatedPosition) {
            holder.itemView.setAlpha(0f);
            holder.itemView.animate().alpha(1f).setDuration(200).start();
            lastAnimatedPosition = position;
        } else {
            holder.itemView.setAlpha(1f);
        }
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private static String trimTrailingZero(Double value) {
        if (value == null) return "";
        if (value == Math.floor(value)) {
            return String.valueOf(value.longValue());
        }
        return String.valueOf(value);
    }

    static class MedViewHolder extends RecyclerView.ViewHolder {
        final TextView tvName;
        final TextView tvDci;
        final TextView tvPosology;
        final Chip chipNeedsReview;
        final ImageButton btnEdit;
        final ImageButton btnDelete;

        MedViewHolder(@NonNull View itemView) {
            super(itemView);
            tvName = itemView.findViewById(R.id.tvMedName);
            tvDci = itemView.findViewById(R.id.tvMedDci);
            tvPosology = itemView.findViewById(R.id.tvMedPosology);
            chipNeedsReview = itemView.findViewById(R.id.chipNeedsReview);
            btnEdit = itemView.findViewById(R.id.btnEditMed);
            btnDelete = itemView.findViewById(R.id.btnDeleteMed);
        }
    }
}
