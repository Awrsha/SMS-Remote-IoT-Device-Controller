package com.example.smscontrol;

public class MessageItem {
    public static final String STATUS_NONE = "";
    public static final String STATUS_SENDING = "sending";
    public static final String STATUS_SENT = "sent";
    public static final String STATUS_DELIVERED = "delivered";
    public static final String STATUS_FAILED = "failed";

    private long id;
    private String type;
    private String content;
    private String time;
    private String deliveryStatus;

    public MessageItem(String type, String content, String time) {
        this(type, content, time, STATUS_NONE);
    }

    public MessageItem(String type, String content, String time, String deliveryStatus) {
        this.id = System.nanoTime();
        this.type = type;
        this.content = content;
        this.time = time;
        this.deliveryStatus = deliveryStatus;
    }

    public long getId() { return id; }
    public String getType() { return type; }
    public String getContent() { return content; }
    public String getTime() { return time; }
    public String getDeliveryStatus() { return deliveryStatus; }
    public void setDeliveryStatus(String deliveryStatus) { this.deliveryStatus = deliveryStatus; }
}