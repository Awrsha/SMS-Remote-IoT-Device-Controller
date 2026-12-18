package com.example.smscontrol;

import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.cardview.widget.CardView;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;
import java.util.List;

public class CommandAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final int VIEW_TYPE_HEADER = 0;
    private static final int VIEW_TYPE_COMMAND = 1;

    private List<CommandItem> commands;
    private OnCommandClickListener listener;
    private OnCommandLongClickListener longClickListener;

    public interface OnCommandClickListener {
        void onCommandClick(CommandItem command);
    }

    public interface OnCommandLongClickListener {
        void onCommandLongClick(CommandItem command, int position);
    }

    public CommandAdapter(List<CommandItem> commands, OnCommandClickListener listener) {
        this.commands = commands;
        this.listener = listener;
    }

    public void setOnLongClickListener(OnCommandLongClickListener listener) {
        this.longClickListener = listener;
    }

    @Override
    public int getItemViewType(int position) {
        return commands.get(position).isHeader() ? VIEW_TYPE_HEADER : VIEW_TYPE_COMMAND;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == VIEW_TYPE_HEADER) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_command_header, parent, false);
            return new HeaderViewHolder(view);
        }
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_command, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder rawHolder, int position) {
        CommandItem command = commands.get(position);

        if (rawHolder instanceof HeaderViewHolder) {
            ((HeaderViewHolder) rawHolder).titleText.setText(command.getLabel());
            return;
        }

        ViewHolder holder = (ViewHolder) rawHolder;
        android.content.Context context = holder.itemView.getContext();
        int surfaceColor = ContextCompat.getColor(context, R.color.surface);
        int surfaceDisabledColor = ContextCompat.getColor(context, R.color.surface_disabled);
        int surfaceAlertColor = ContextCompat.getColor(context, R.color.surface_alert);

        // The Sensors card shows a real open/closed door icon reflecting its on/off state,
        // instead of a plain emoji -- every other card keeps the emoji icon as before.
        if ("sensors".equals(command.getCommandKey())) {
            holder.iconText.setVisibility(View.GONE);
            holder.iconImage.setVisibility(View.VISIBLE);
            holder.iconImage.setImageResource(command.getCurrentState() ? R.drawable.ic_door_closed : R.drawable.ic_door_open);
        } else {
            holder.iconText.setVisibility(View.VISIBLE);
            holder.iconImage.setVisibility(View.GONE);
            holder.iconText.setText(command.getIcon());
        }
        holder.labelText.setText(command.getLabel());
        holder.descText.setText(command.getDescription());

        // Alert state (e.g. PIR motion detected) takes visual priority over everything else:
        // a red card that "heartbeat" pulses its shadow for the first 30 seconds, then settles
        // into a steady red until acknowledged.
        if (command.isAlert()) {
            holder.cardView.setCardBackgroundColor(surfaceAlertColor);
            holder.iconText.setAlpha(1.0f);
            holder.iconImage.setAlpha(1.0f);
            holder.labelText.setAlpha(1.0f);
            holder.descText.setAlpha(1.0f);
            holder.progressBar.setVisibility(View.GONE);
            startOrUpdateHeartbeat(holder, command, context);
        }
        // Disabled state
        else if (command.isDisabled()) {
            stopHeartbeat(holder);
            holder.cardView.setCardBackgroundColor(surfaceDisabledColor);
            holder.cardView.setCardElevation(dp(context, 0));
            holder.iconText.setAlpha(0.5f);
            holder.iconImage.setAlpha(0.5f);
            holder.labelText.setAlpha(0.5f);
            holder.descText.setAlpha(0.5f);
            holder.toggleContainer.setVisibility(View.GONE);
            holder.progressBar.setVisibility(View.GONE);
        }
        // Loading state
        else if (command.isLoading()) {
            stopHeartbeat(holder);
            holder.cardView.setCardBackgroundColor(surfaceColor);
            holder.cardView.setCardElevation(dp(context, 0));
            holder.progressBar.setVisibility(View.VISIBLE);
            holder.iconText.setAlpha(0.3f);
            holder.iconImage.setAlpha(0.3f);
            holder.toggleContainer.setAlpha(0.5f);
            holder.labelText.setAlpha(0.7f);
            holder.descText.setAlpha(0.5f);
        } else {
            stopHeartbeat(holder);
            holder.cardView.setCardBackgroundColor(surfaceColor);
            holder.cardView.setCardElevation(dp(context, 0));
            holder.progressBar.setVisibility(View.GONE);
            holder.iconText.setAlpha(1.0f);
            holder.iconImage.setAlpha(1.0f);
            holder.toggleContainer.setAlpha(1.0f);
            holder.labelText.setAlpha(1.0f);
            holder.descText.setAlpha(1.0f);
        }

        // Toggle visibility and state
        if (command.isToggleable()) {
            holder.toggleContainer.setVisibility(View.VISIBLE);
            Boolean previousState = (Boolean) holder.toggleCircle.getTag();
            boolean shouldAnimate = previousState != null && previousState != command.getCurrentState();
            updateToggleUI(holder, command.getCurrentState(), shouldAnimate);
            holder.toggleCircle.setTag(command.getCurrentState());
        } else {
            holder.toggleContainer.setVisibility(View.GONE);
        }

        // Click listeners
        holder.itemView.setOnClickListener(v -> {
            if (listener != null && !command.isLoading()) {
                animateClick(holder.cardView);
                listener.onCommandClick(command);
            }
        });

        holder.itemView.setOnLongClickListener(v -> {
            if (longClickListener != null && !command.isLoading()) {
                animateLongClick(holder.cardView);
                longClickListener.onCommandLongClick(command, position);
                return true;
            }
            return false;
        });
    }

    private float dp(android.content.Context context, float dp) {
        return dp * context.getResources().getDisplayMetrics().density;
    }

    /** Pulses the alert card's shadow like a heartbeat for the first 30s after the alert began, then settles to a steady raised shadow. */
    private void startOrUpdateHeartbeat(ViewHolder holder, CommandItem command, android.content.Context context) {
        long elapsed = System.currentTimeMillis() - command.getAlertStartTimeMillis();
        long remaining = 30_000L - elapsed;

        if (remaining <= 0) {
            stopHeartbeat(holder);
            holder.cardView.setCardElevation(dp(context, 6));
            return;
        }

        // Already pulsing on this view -- don't restart the animation on every rebind
        // (e.g. from scrolling or notifyDataSetChanged).
        if (holder.heartbeatAnimator != null && holder.heartbeatAnimator.isRunning()) return;

        ObjectAnimator pulse = ObjectAnimator.ofFloat(holder.cardView, "cardElevation", dp(context, 3), dp(context, 14));
        pulse.setDuration(500);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.start();
        holder.heartbeatAnimator = pulse;

        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (holder.heartbeatAnimator == pulse) {
                pulse.cancel();
                holder.heartbeatAnimator = null;
                holder.cardView.setCardElevation(dp(context, 6));
            }
        }, remaining);
    }

    private void stopHeartbeat(ViewHolder holder) {
        if (holder.heartbeatAnimator != null) {
            holder.heartbeatAnimator.cancel();
            holder.heartbeatAnimator = null;
        }
    }

    private void updateToggleUI(ViewHolder holder, boolean isOn, boolean animate) {
        android.content.Context context = holder.itemView.getContext();
        int colorOn = ContextCompat.getColor(context, R.color.toggle_track_on);
        int colorOff = ContextCompat.getColor(context, R.color.toggle_track_off);
        float density = context.getResources().getDisplayMetrics().density;

        // Calculate translation: container width (51dp) - circle width (27dp) - padding (4dp) = 20dp
        float targetTranslation = isOn ? 20f * density : 0f;

        if (animate) {
            // Smooth translation animation
            ObjectAnimator translationAnim = ObjectAnimator.ofFloat(
                    holder.toggleCircle,
                    "translationX",
                    targetTranslation
            );
            translationAnim.setDuration(300);
            translationAnim.setInterpolator(new OvershootInterpolator(1.2f));
            translationAnim.start();

            // Color transition animation with rounded corners
            ValueAnimator colorAnim = ValueAnimator.ofObject(
                    new ArgbEvaluator(),
                    isOn ? colorOff : colorOn,
                    isOn ? colorOn : colorOff
            );
            colorAnim.setDuration(300);
            colorAnim.addUpdateListener(animator -> {
                GradientDrawable drawable = new GradientDrawable();
                drawable.setShape(GradientDrawable.RECTANGLE);
                drawable.setCornerRadius(16 * density);
                drawable.setColor((int) animator.getAnimatedValue());
                holder.toggleBackground.setBackground(drawable);
            });
            colorAnim.start();

            // Scale animation for feedback
            holder.toggleCircle.animate()
                    .scaleX(1.1f)
                    .scaleY(1.1f)
                    .setDuration(150)
                    .withEndAction(() ->
                            holder.toggleCircle.animate()
                                    .scaleX(1f)
                                    .scaleY(1f)
                                    .setDuration(150)
                                    .start()
                    )
                    .start();
        } else {
            holder.toggleCircle.setTranslationX(targetTranslation);

            GradientDrawable drawable = new GradientDrawable();
            drawable.setShape(GradientDrawable.RECTANGLE);
            drawable.setCornerRadius(16 * density);
            drawable.setColor(isOn ? colorOn : colorOff);
            holder.toggleBackground.setBackground(drawable);
        }

    }

    private void animateClick(View view) {
        view.animate()
                .scaleX(0.96f)
                .scaleY(0.96f)
                .setDuration(100)
                .withEndAction(() -> view.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(100)
                        .setInterpolator(new OvershootInterpolator(2f))
                        .start())
                .start();
    }

    private void animateLongClick(View view) {
        view.animate()
                .scaleX(0.94f)
                .scaleY(0.94f)
                .setDuration(200)
                .withEndAction(() -> view.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(200)
                        .setInterpolator(new OvershootInterpolator(1.5f))
                        .start())
                .start();
    }

    @Override
    public int getItemCount() {
        return commands.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        CardView cardView;
        TextView iconText, labelText, descText;
        ImageView iconImage;
        ProgressBar progressBar;
        View toggleContainer, toggleBackground, toggleCircle;
        ObjectAnimator heartbeatAnimator;

        ViewHolder(View itemView) {
            super(itemView);
            cardView = (CardView) itemView;
            iconText = itemView.findViewById(R.id.iconText);
            iconImage = itemView.findViewById(R.id.iconImage);
            labelText = itemView.findViewById(R.id.labelText);
            descText = itemView.findViewById(R.id.descText);
            progressBar = itemView.findViewById(R.id.progressBar);
            toggleContainer = itemView.findViewById(R.id.toggleContainer);
            toggleBackground = itemView.findViewById(R.id.toggleBackground);
            toggleCircle = itemView.findViewById(R.id.toggleCircle);
        }
    }

    static class HeaderViewHolder extends RecyclerView.ViewHolder {
        TextView titleText;

        HeaderViewHolder(View itemView) {
            super(itemView);
            titleText = itemView.findViewById(R.id.headerTitleText);
        }
    }
}
