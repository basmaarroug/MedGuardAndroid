package com.medguard.ai.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.medguard.ai.R;
import com.medguard.ai.model.AnalysisResponse.InteractionAlert;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Adapter affichant les cartes d'alertes triées par gravité (HIGH rouge, MODERATE orange, LOW bleu).
 */
public class AlertAdapter extends RecyclerView.Adapter<AlertAdapter.AlertViewHolder> {

    private final List<InteractionAlert> alerts = new ArrayList<>();
    private int lastAnimatedPosition = -1;

    public void setAlerts(List<InteractionAlert> newAlerts) {
        alerts.clear();
        if (newAlerts != null) {
            alerts.addAll(newAlerts);
            alerts.sort((a, b) -> {
                int cmp = Integer.compare(severityRank(a.severity), severityRank(b.severity));
                if (cmp != 0) return cmp;
                String ta = a.title != null ? a.title : "";
                String tb = b.title != null ? b.title : "";
                return ta.compareToIgnoreCase(tb);
            });
        }
        lastAnimatedPosition = -1;
        notifyDataSetChanged();
    }

    private static int severityRank(String severity) {
        if (severity == null) return 3;
        switch (severity.toUpperCase(Locale.ROOT)) {
            case "HIGH":
                return 0;
            case "MODERATE":
                return 1;
            case "LOW":
                return 2;
            default:
                return 3;
        }
    }

    @NonNull
    @Override
    public AlertViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_alert, parent, false);
        return new AlertViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull AlertViewHolder holder, int position) {
        InteractionAlert alert = alerts.get(position);
        Context ctx = holder.itemView.getContext();

        String sev = alert.severity != null ? alert.severity.toUpperCase(Locale.ROOT) : "LOW";
        holder.chipSeverity.setText(sev);
        holder.tvTitle.setText(alert.title != null ? alert.title : "");
        holder.tvDescription.setText(alert.description != null ? alert.description : "");
        holder.tvRecommendation.setText(ctx.getString(
                R.string.alert_advice_format,
                alert.recommendation != null ? alert.recommendation : ""
        ));

        int accentColor;
        int bgColor;
        int iconRes;
        if ("HIGH".equals(sev)) {
            accentColor = ContextCompat.getColor(ctx, R.color.mg_danger);
            bgColor = ContextCompat.getColor(ctx, R.color.mg_danger_bg);
            iconRes = R.drawable.ic_error;
        } else if ("MODERATE".equals(sev)) {
            accentColor = ContextCompat.getColor(ctx, R.color.mg_warning);
            bgColor = ContextCompat.getColor(ctx, R.color.mg_warning_bg);
            iconRes = R.drawable.ic_warning;
        } else {
            accentColor = ContextCompat.getColor(ctx, R.color.mg_secondary);
            bgColor = ContextCompat.getColor(ctx, R.color.mg_secondary_container);
            iconRes = R.drawable.ic_info;
        }

        holder.ivIcon.setImageResource(iconRes);
        ImageViewCompat.setImageTintList(holder.ivIcon, ColorStateList.valueOf(accentColor));
        holder.chipSeverity.setChipBackgroundColor(ColorStateList.valueOf(accentColor));
        holder.chipSeverity.setTextColor(ContextCompat.getColor(ctx, R.color.mg_on_status));
        holder.cardRoot.setCardBackgroundColor(bgColor);
        holder.cardRoot.setStrokeColor(accentColor);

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
        return alerts.size();
    }

    static class AlertViewHolder extends RecyclerView.ViewHolder {
        final MaterialCardView cardRoot;
        final ImageView ivIcon;
        final Chip chipSeverity;
        final TextView tvTitle;
        final TextView tvDescription;
        final TextView tvRecommendation;

        AlertViewHolder(@NonNull View itemView) {
            super(itemView);
            cardRoot = itemView.findViewById(R.id.cardAlertRoot);
            ivIcon = itemView.findViewById(R.id.ivAlertIcon);
            chipSeverity = itemView.findViewById(R.id.chipAlertSeverity);
            tvTitle = itemView.findViewById(R.id.tvAlertTitle);
            tvDescription = itemView.findViewById(R.id.tvAlertDescription);
            tvRecommendation = itemView.findViewById(R.id.tvAlertRecommendation);
        }
    }
}
