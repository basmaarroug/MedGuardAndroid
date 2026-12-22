package com.medguard.ai.ui.home;

import android.net.Uri;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.medguard.ai.R;
import java.util.ArrayList;
import java.util.List;

/**
 * Adapter horizontal affichant les miniatures des photos sélectionnées avec bouton de suppression (X).
 */
public class SelectedImageAdapter extends RecyclerView.Adapter<SelectedImageAdapter.ThumbViewHolder> {

    public interface OnRemoveClickListener {
        void onRemovePhoto(int position);
    }

    private final List<Uri> uris = new ArrayList<>();
    private final OnRemoveClickListener listener;
    private boolean interactionsEnabled = true;

    public SelectedImageAdapter(OnRemoveClickListener listener) {
        this.listener = listener;
    }

    public void setItems(List<Uri> newUris) {
        uris.clear();
        if (newUris != null) {
            uris.addAll(newUris);
        }
        notifyDataSetChanged();
    }

    public void setInteractionsEnabled(boolean enabled) {
        this.interactionsEnabled = enabled;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ThumbViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_selected_image, parent, false);
        return new ThumbViewHolder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull ThumbViewHolder holder, int position) {
        Uri uri = uris.get(position);
        holder.ivThumbnail.setImageURI(uri);
        holder.btnRemove.setEnabled(interactionsEnabled);
        holder.btnRemove.setAlpha(interactionsEnabled ? 1.0f : 0.4f);
        holder.btnRemove.setOnClickListener(v -> {
            if (!interactionsEnabled) return;
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && listener != null) {
                listener.onRemovePhoto(pos);
            }
        });
    }

    @Override
    public int getItemCount() {
        return uris.size();
    }

    static class ThumbViewHolder extends RecyclerView.ViewHolder {
        final ImageView ivThumbnail;
        final View btnRemove;

        ThumbViewHolder(@NonNull View itemView) {
            super(itemView);
            ivThumbnail = itemView.findViewById(R.id.ivThumbnail);
            btnRemove = itemView.findViewById(R.id.btnRemovePhoto);
        }
    }
}
