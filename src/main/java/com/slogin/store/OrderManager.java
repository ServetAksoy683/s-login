package com.slogin.store;

import com.slogin.SLogin;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** orders.yml: tum siparisler. Metodlar synchronized (HTTP thread'leri + sunucu thread'i). */
public class OrderManager {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final SLogin plugin;
    private final File file;
    private final Map<String, Order> orders = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public OrderManager(SLogin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "orders.yml");
    }

    public synchronized void load() {
        orders.clear();
        if (!file.exists()) {
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection root = y.getConfigurationSection("orders");
        if (root == null) {
            return;
        }
        for (String id : root.getKeys(false)) {
            ConfigurationSection s = root.getConfigurationSection(id);
            if (s == null) continue;
            try {
                Order o = new Order();
                o.id = id;
                o.uuid = UUID.fromString(s.getString("uuid"));
                o.playerName = s.getString("name", "?");
                o.method = s.getString("method", "cash");
                o.currency = s.getString("currency", "tl");
                o.status = s.getString("status", Order.FAILED);
                o.total = s.getDouble("total");
                o.created = s.getLong("created");
                o.paidAt = s.getLong("paid-at");
                o.delivered = s.getBoolean("delivered");
                String rec = s.getString("recipient", "");
                if (!rec.isEmpty()) o.recipient = UUID.fromString(rec);
                o.recipientName = s.getString("recipient-name", "");
                o.note = s.getString("note", "");
                o.commands.addAll(s.getStringList("commands"));
                o.email = s.getString("email", "");
                o.phone = s.getString("phone", "");
                for (Map<?, ?> raw : s.getMapList("lines")) {
                    Order.Line l = new Order.Line();
                    l.productId = String.valueOf(raw.get("product"));
                    l.name = String.valueOf(raw.get("name"));
                    l.qty = ((Number) raw.get("qty")).intValue();
                    l.price = ((Number) raw.get("price")).doubleValue();
                    o.lines.add(l);
                }
                orders.put(id, o);
            } catch (Exception e) {
                plugin.getLogger().warning("Bozuk siparis atlandi: " + id);
            }
        }
    }

    public synchronized void save() {
        YamlConfiguration y = new YamlConfiguration();
        for (Order o : orders.values()) {
            String p = "orders." + o.id;
            y.set(p + ".uuid", o.uuid.toString());
            y.set(p + ".name", o.playerName);
            y.set(p + ".method", o.method);
            y.set(p + ".currency", o.currency);
            y.set(p + ".status", o.status);
            y.set(p + ".total", o.total);
            y.set(p + ".created", o.created);
            y.set(p + ".paid-at", o.paidAt);
            y.set(p + ".delivered", o.delivered);
            if (o.recipient != null) {
                y.set(p + ".recipient", o.recipient.toString());
                y.set(p + ".recipient-name", o.recipientName);
            }
            if (!o.note.isEmpty()) y.set(p + ".note", o.note);
            if (!o.commands.isEmpty()) y.set(p + ".commands", o.commands);
            y.set(p + ".email", o.email);
            y.set(p + ".phone", o.phone);
            List<Map<String, Object>> lines = new ArrayList<>();
            for (Order.Line l : o.lines) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("product", l.productId);
                m.put("name", l.name);
                m.put("qty", l.qty);
                m.put("price", l.price);
                lines.add(m);
            }
            y.set(p + ".lines", lines);
        }
        try {
            plugin.getDataFolder().mkdirs();
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("orders.yml kaydedilemedi: " + e.getMessage());
        }
    }

    /** PayTR merchant_oid sadece harf/rakam kabul eder; bu yuzden ID'ler alfanumerik. */
    public synchronized String newId() {
        while (true) {
            StringBuilder sb = new StringBuilder("WM");
            for (int i = 0; i < 8; i++) {
                sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
            }
            String id = sb.toString();
            if (!orders.containsKey(id)) {
                return id;
            }
        }
    }

    public synchronized void add(Order o) {
        orders.put(o.id, o);
        save();
    }

    public synchronized Order get(String id) {
        return id == null ? null : orders.get(id.toUpperCase());
    }

    public synchronized List<Order> forPlayer(UUID uuid, int limit) {
        List<Order> out = new ArrayList<>();
        List<Order> all = new ArrayList<>(orders.values());
        for (int i = all.size() - 1; i >= 0 && out.size() < limit; i--) {
            Order o = all.get(i);
            boolean gift = uuid.equals(o.recipient) && (Order.PAID.equals(o.status) || Order.DELIVERED.equals(o.status));
            if (o.uuid.equals(uuid) || gift) out.add(o);
        }
        return out;
    }

    public synchronized List<Order> withStatus(String status, int limit) {
        List<Order> out = new ArrayList<>();
        List<Order> all = new ArrayList<>(orders.values());
        for (int i = all.size() - 1; i >= 0 && out.size() < limit; i--) {
            if (status == null || all.get(i).status.equals(status)) out.add(all.get(i));
        }
        return out;
    }

    public synchronized List<Order> undelivered(UUID uuid) {
        List<Order> out = new ArrayList<>();
        for (Order o : orders.values()) {
            if (o.target().equals(uuid) && Order.PAID.equals(o.status) && !o.delivered) out.add(o);
        }
        return out;
    }

    public synchronized int countPending(UUID uuid, String status) {
        int n = 0;
        for (Order o : orders.values()) {
            if (o.uuid.equals(uuid) && o.status.equals(status)) n++;
        }
        return n;
    }

    /** Bu urun icin odeme bekleyen ya da odenmis ama teslim edilmemis siparis var mi? */
    public synchronized boolean hasOpenOrdersFor(String productId) {
        for (Order o : orders.values()) {
            boolean open = Order.PENDING_CASH.equals(o.status) || Order.PENDING_CARD.equals(o.status)
                    || (Order.PAID.equals(o.status) && !o.delivered);
            if (!open) continue;
            for (Order.Line l : o.lines) {
                if (l.productId.equals(productId)) return true;
            }
        }
        return false;
    }

    /** Teslimat hakkini atomik olarak alir; baska bir thread zaten aldiysa false doner (cift teslimat engeli). */
    public synchronized boolean claimDelivery(Order o) {
        if (o.delivered || !Order.PAID.equals(o.status)) {
            return false;
        }
        o.delivered = true;
        o.status = Order.DELIVERED;
        save();
        return true;
    }

    public synchronized void releaseDelivery(Order o) {
        o.delivered = false;
        o.status = Order.PAID;
        save();
    }

    /** Beklemedeki siparisi odendi yapar; zaten odenmis/iptalse false. */
    public synchronized boolean markPaid(Order o) {
        if (!Order.PENDING_CASH.equals(o.status) && !Order.PENDING_CARD.equals(o.status)) {
            return false;
        }
        o.status = Order.PAID;
        o.paidAt = System.currentTimeMillis();
        save();
        return true;
    }

    public synchronized boolean setStatusIfPending(Order o, String status) {
        if (!Order.PENDING_CASH.equals(o.status) && !Order.PENDING_CARD.equals(o.status)) {
            return false;
        }
        o.status = status;
        save();
        return true;
    }

    /** Sonuclanmis siparisleri siler (bekleyen ya da teslim edilmemisler silinmez). */
    public synchronized int purge(java.util.Set<String> statuses) {
        int before = orders.size();
        orders.values().removeIf(o -> statuses.contains(o.status));
        int removed = before - orders.size();
        if (removed > 0) save();
        return removed;
    }
}
