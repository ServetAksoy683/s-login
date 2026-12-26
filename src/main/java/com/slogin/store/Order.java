package com.slogin.store;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class Order {

    public static final String PENDING_CASH = "PENDING_CASH";
    public static final String PENDING_CARD = "PENDING_CARD";
    public static final String PAID = "PAID";
    public static final String DELIVERED = "DELIVERED";
    public static final String REJECTED = "REJECTED";
    public static final String FAILED = "FAILED";

    public static class Line {
        public String productId;
        public String name;
        public int qty;
        public double price;
    }

    public String id;
    public UUID uuid;
    public String playerName;
    public String method; // cash | card | balance
    public String currency = "tl";
    public String status;
    public double total;
    public long created;
    public long paidAt;
    public boolean delivered;
    public UUID recipient; // hediye ise alan oyuncu
    public String recipientName = "";
    public String note = ""; // odul siparislerinde baslik
    public final List<String> commands = new ArrayList<>();
    public String email = "";
    public String phone = "";
    public final List<Line> lines = new ArrayList<>();

    public UUID target() {
        return recipient != null ? recipient : uuid;
    }

    public String summary() {
        if (!note.isEmpty()) return note;
        StringBuilder sb = new StringBuilder();
        for (Line l : lines) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(l.name).append(" x").append(l.qty);
        }
        return sb.toString();
    }
}
