package com.example.smscontrol;

import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;
import java.util.List;

public class MessageAdapter extends RecyclerView.Adapter<MessageAdapter.ViewHolder> {
    private List<MessageItem> messages;

    public MessageAdapter(List<MessageItem> messages) {
        this.messages = messages;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_message, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        MessageItem message = messages.get(position);
        holder.contentText.setText(message.getContent());
        holder.timeText.setText(message.getTime());

        android.content.Context context = holder.itemView.getContext();
        int textOnAccent = ContextCompat.getColor(context, R.color.text_on_accent);
        int textPrimary = ContextCompat.getColor(context, R.color.text_primary);
        int textSecondary = ContextCompat.getColor(context, R.color.text_secondary);

        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) holder.messageContainer.getLayoutParams();

        if (message.getType().equals("SENT")) {
            holder.rootLayout.setGravity(Gravity.END);
            holder.messageContainer.setBackgroundResource(R.drawable.bg_bubble_sent);
            holder.contentText.setTextColor(textOnAccent);
            holder.timeText.setTextColor(textOnAccent);
            holder.timeText.setAlpha(0.7f);
            params.setMargins(80, 4, 0, 4);

            String status = message.getDeliveryStatus();
            if (status != null && !status.isEmpty()) {
                holder.deliveryStatusText.setVisibility(View.VISIBLE);
                holder.deliveryStatusText.setTextColor(textOnAccent);
                holder.deliveryStatusText.setAlpha(0.85f);
                switch (status) {
                    case MessageItem.STATUS_SENDING:
                        holder.deliveryStatusText.setText("🕓");
                        break;
                    case MessageItem.STATUS_SENT:
                        holder.deliveryStatusText.setText("✓");
                        break;
                    case MessageItem.STATUS_DELIVERED:
                        holder.deliveryStatusText.setText("✓✓");
                        break;
                    case MessageItem.STATUS_FAILED:
                        holder.deliveryStatusText.setText("⚠");
                        holder.deliveryStatusText.setAlpha(1f);
                        break;
                    default:
                        holder.deliveryStatusText.setVisibility(View.GONE);
                }
            } else {
                holder.deliveryStatusText.setVisibility(View.GONE);
            }
        } else {
            holder.rootLayout.setGravity(Gravity.START);
            holder.messageContainer.setBackgroundResource(R.drawable.bg_bubble_received);
            holder.contentText.setTextColor(textPrimary);
            holder.timeText.setTextColor(textSecondary);
            params.setMargins(0, 4, 80, 4);
            holder.deliveryStatusText.setVisibility(View.GONE);
        }

        holder.messageContainer.setLayoutParams(params);
    }

    @Override
    public int getItemCount() {
        return messages.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        TextView contentText, timeText, deliveryStatusText;
        LinearLayout rootLayout, messageContainer;

        ViewHolder(View itemView) {
            super(itemView);
            rootLayout = (LinearLayout) itemView;
            messageContainer = itemView.findViewById(R.id.messageContainer);
            contentText = itemView.findViewById(R.id.contentText);
            timeText = itemView.findViewById(R.id.timeText);
            deliveryStatusText = itemView.findViewById(R.id.deliveryStatusText);
        }
    }
}