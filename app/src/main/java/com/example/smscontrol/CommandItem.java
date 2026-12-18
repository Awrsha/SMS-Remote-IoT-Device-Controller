package com.example.smscontrol;

public class CommandItem {
    private String icon;
    private String label;
    private String description;
    private String command;
    private String commandKey;
    private boolean toggleable;
    private boolean currentState;
    private boolean isLoading;
    private boolean isDisabled;
    private boolean isAlert; // e.g. PIR motion detected -- shows a red alert card + locked icon until acknowledged
    private long alertStartTimeMillis;
    private int originalOrder; // stable position used to re-sort the list (enabled items keep this order; disabled items sink to the bottom)
    private final boolean isHeader;

    public CommandItem(String icon, String label, String description, String command, String commandKey, boolean toggleable, boolean initialState) {
        this.icon = icon;
        this.label = label;
        this.description = description;
        this.command = command;
        this.commandKey = commandKey;
        this.toggleable = toggleable;
        this.currentState = initialState;
        this.isLoading = false;
        this.isDisabled = false;
        this.isHeader = false;
    }

    private CommandItem(String headerTitle, String syntheticKey) {
        this.label = headerTitle;
        this.commandKey = syntheticKey;
        this.icon = "";
        this.description = "";
        this.command = "";
        this.toggleable = false;
        this.currentState = false;
        this.isLoading = false;
        this.isDisabled = false;
        this.isHeader = true;
    }

    /** Creates a non-interactive section-header row (spans the full grid width, never toggled/disabled/clicked). */
    public static CommandItem createHeader(String title, String syntheticKey) {
        return new CommandItem(title, syntheticKey);
    }

    public boolean isHeader() { return isHeader; }

    // Getters and Setters
    public String getIcon() {
        return isDisabled ? "❌" : icon;
    }

    public String getOriginalIcon() {
        return icon;
    }

    public String getLabel() { return label; }
    public void setLabel(String label) { this.label = label; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getCommand() { return command; }
    public void setCommand(String command) { this.command = command; }
    public void setIcon(String icon) { this.icon = icon; }

    public String getCommandBase() {
        return command;
    }

    public void setOn(boolean state) {
        this.currentState = state;
    }

    public void setSubtitle(String subtitle) {
        this.description = subtitle;
    }

    public String getCommandKey() { return commandKey; }
    public void setCommandKey(String commandKey) { this.commandKey = commandKey; }
    public boolean isToggleable() { return toggleable && !isDisabled; }
    public boolean getCurrentState() { return currentState; }
    public void setCurrentState(boolean state) { this.currentState = state; }
    public boolean isLoading() { return isLoading; }
    public void setLoading(boolean loading) { this.isLoading = loading; }
    public boolean isDisabled() { return isHeader ? false : isDisabled; }
    public void setDisabled(boolean disabled) { if (!isHeader) this.isDisabled = disabled; }
    public boolean isAlert() { return isAlert; }
    public void setAlert(boolean alert) {
        this.isAlert = alert;
        if (alert) this.alertStartTimeMillis = System.currentTimeMillis();
    }
    public long getAlertStartTimeMillis() { return alertStartTimeMillis; }
    public int getOriginalOrder() { return originalOrder; }
    public void setOriginalOrder(int originalOrder) { this.originalOrder = originalOrder; }

    // Compatibility methods
    public String getTitle() { return label; }
    public String getSubtitle() { return description; }
    public String getKey() { return commandKey; }
    public boolean isOn() { return currentState; }
}