package com.slogin.store;

import com.slogin.SLogin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Magaza is mantigi: siparis olusturma, odeme onayi, envantere teslimat, admin bildirimi. */
public class StoreService {

    public static class ReqItem {
        public final String id;
        public final int qty;

        public ReqItem(String id, int qty) {
            this.id = id;
            this.qty = qty;
        }
    }

    private final SLogin plugin;
    private final ProductManager products;
    private final OrderManager orders;
    private final PayTrClient paytr;
    private final CoinService coins;
    private ApiServer api;

    public StoreService(SLogin plugin) {
        this.plugin = plugin;
        this.products = new ProductManager(plugin);
        this.orders = new OrderManager(plugin);
        this.paytr = new PayTrClient(plugin);
        this.coins = new CoinService(plugin);
    }

    public void start() {
        products.load();
        orders.load();
        api = new ApiServer(plugin, this);
        api.start();
    }

    public void stop() {
        if (api != null) {
            api.stop();
        }
        orders.save();
    }

    public void reloadProducts() {
        products.load();
    }

    public ProductManager products() {
        return products;
    }

    public OrderManager orders() {
        return orders;
    }

    public CoinService coins() {
        return coins;
    }

    public PayTrClient paytr() {
        return paytr;
    }

    public boolean isAdmin(UUID uuid, String name) {
        for (String a : plugin.getConfig().getStringList("store.admins")) {
            if (a.equalsIgnoreCase(name)) {
                return true;
            }
        }
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            return online.isOp() || online.hasPermission("slogin.admin");
        }
        return Bukkit.getOfflinePlayer(uuid).isOp();
    }

    // ------------------------------------------------------------------ siparis

    public Order createOrder(UUID uuid, String playerName, List<ReqItem> items, String method,
                             String email, String phone) throws StoreException {
        boolean cashOn = plugin.getConfig().getBoolean("store.cash.enabled", true);
        String provider = plugin.getConfig().getString("store.card.provider", "disabled").toLowerCase(Locale.ROOT);
        boolean cardOn = !provider.equals("disabled");

        if (method.equals("balance") && !coins.available()) {
            throw new StoreException(400, "COIN_DISABLED", "Bakiye ile ödeme şu an kullanılamıyor.");
        }
        if (method.equals("cash") && !cashOn) {
            throw new StoreException(400, "CASH_DISABLED", "Elden ödeme şu an kapalı.");
        }
        if (method.equals("card") && !cardOn) {
            throw new StoreException(400, "CARD_DISABLED", "Kart ödemesi henüz aktif değil.");
        }
        if (!method.equals("cash") && !method.equals("card") && !method.equals("balance")) {
            throw new StoreException(400, "BAD_METHOD", "Geçersiz ödeme yöntemi.");
        }
        if (items.isEmpty() || items.size() > 20) {
            throw new StoreException(400, "BAD_ITEMS", "Sepet boş ya da çok büyük.");
        }
        if (orders.countPending(uuid, Order.PENDING_CASH) >= plugin.getConfig().getInt("store.max-pending-cash", 3)
                && method.equals("cash")) {
            throw new StoreException(429, "TOO_MANY_PENDING", "Onay bekleyen çok fazla siparişin var.");
        }

        int maxQty = plugin.getConfig().getInt("store.max-qty", 10);
        Order o = new Order();
        o.id = orders.newId();
        o.uuid = uuid;
        o.playerName = playerName;
        o.method = method;
        o.created = System.currentTimeMillis();
        o.email = email == null ? "" : email;
        o.phone = phone == null ? "" : phone;

        BigDecimal total = BigDecimal.ZERO;
        String currency = null;
        for (ReqItem r : items) {
            Product p = products.getActive(r.id);
            if (p == null) {
                throw new StoreException(400, "UNKNOWN_PRODUCT", "Ürün bulunamadı: " + r.id);
            }
            if (r.qty < 1 || r.qty > maxQty) {
                throw new StoreException(400, "BAD_QTY", "Adet 1 ile " + maxQty + " arasında olmalı.");
            }
            if (currency == null) {
                currency = p.currency;
            } else if (!currency.equals(p.currency)) {
                throw new StoreException(400, "MIXED_CURRENCY", "Bakiye ürünleri ile TL ürünleri ayrı ödenir.");
            }
            Order.Line l = new Order.Line();
            l.productId = p.id;
            l.name = p.name;
            l.qty = r.qty;
            l.price = p.price;
            o.lines.add(l);
            total = total.add(BigDecimal.valueOf(p.price).multiply(BigDecimal.valueOf(r.qty)));
        }
        o.currency = currency == null ? "tl" : currency;
        if (o.currency.equals("coin") != method.equals("balance")) {
            throw new StoreException(400, "BAD_METHOD", o.currency.equals("coin")
                    ? "Bu ürünler sadece bakiye ile alınır." : "Bu ürünler bakiye ile alınamaz.");
        }
        o.total = total.setScale(2, RoundingMode.HALF_UP).doubleValue();
        if (o.total <= 0) {
            throw new StoreException(400, "BAD_TOTAL", "Toplam tutar geçersiz.");
        }
        o.status = method.equals("card") ? Order.PENDING_CARD : Order.PENDING_CASH;
        orders.add(o);

        if (method.equals("balance")) {
            boolean ok;
            try {
                ok = coins.withdraw(uuid, o.total);
            } catch (StoreException e) {
                fail(o);
                throw e;
            }
            if (!ok) {
                fail(o);
                throw new StoreException(402, "INSUFFICIENT_FUNDS", "Bakiyen yetersiz.");
            }
            markPaid(o, "bakiye");
            return o;
        }

        if (method.equals("cash")) {
            notifyAdminsNewCash(o);
        }
        return o;
    }

    /** Odemeyi onaylar (admin onayi, PayTR callback ya da test). Zaten islenmisse false. */
    public boolean markPaid(Order o, String by) {
        if (!orders.markPaid(o)) {
            return false;
        }
        plugin.getLogger().info("Siparis odendi: " + o.id + " (" + o.playerName + ", " + o.total + " TL) - " + by);
        Player p = Bukkit.getPlayer(o.uuid);
        if (p != null && plugin.sessions().isAuthenticated(o.uuid)) {
            deliverPending(p);
        }
        return true;
    }

    public boolean reject(Order o, String by) {
        boolean ok = orders.setStatusIfPending(o, Order.REJECTED);
        if (ok) {
            plugin.getLogger().info("Siparis reddedildi: " + o.id + " - " + by);
        }
        return ok;
    }

    public void fail(Order o) {
        orders.setStatusIfPending(o, Order.FAILED);
    }

    // ----------------------------------------------------------------- teslimat

    /** Oyuncunun odenmis ama teslim edilmemis siparislerini envantere ekler. */
    public void deliverPending(Player player) {
        for (Order o : orders.undelivered(player.getUniqueId())) {
            deliver(player, o);
        }
    }

    private void deliver(Player player, Order o) {
        if (!orders.claimDelivery(o)) {
            return;
        }
        Runnable retired = () -> orders.releaseDelivery(o);
        player.getScheduler().run(plugin, task -> giveAll(player, o), retired);
    }

    private void giveAll(Player player, Order o) {
        boolean dropped = false;
        for (Order.Line line : o.lines) {
            Product p = products.getAny(line.productId);
            if (p == null) {
                plugin.getLogger().warning("Teslimat: urun bulunamadi " + line.productId + " (siparis " + o.id + ")");
                continue;
            }
            for (int n = 0; n < line.qty; n++) {
                for (Product.ItemSpec spec : p.items) {
                    ItemStack stack = buildItem(spec);
                    if (stack == null) {
                        continue;
                    }
                    Map<Integer, ItemStack> left = player.getInventory().addItem(stack);
                    for (ItemStack rest : left.values()) {
                        player.getWorld().dropItemNaturally(player.getLocation(), rest);
                        dropped = true;
                    }
                }
                if (!p.rankGroup.isEmpty()) {
                    String rankCmd = plugin.getConfig().getString("store.rank-command", "lp user %player% parent add %group%")
                            .replace("%player%", player.getName()).replace("%group%", p.rankGroup);
                    Bukkit.getGlobalRegionScheduler().run(plugin,
                            t -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), rankCmd));
                }
                // %amount% icermeyen komutlar her adet icin bir kez calisir
                for (String cmd : p.commands) {
                    if (cmd.isBlank() || cmd.startsWith("#") || cmd.contains("%amount%")) {
                        continue;
                    }
                    runDeliveryCommand(cmd.replace("%player%", player.getName()), o.id);
                }
            }
            // %amount% iceren komutlar siparisteki adetle TEK SEFER calisir (ornek: crate giveKey anahtar %player% %amount%)
            for (String cmd : p.commands) {
                if (cmd.isBlank() || cmd.startsWith("#") || !cmd.contains("%amount%")) {
                    continue;
                }
                runDeliveryCommand(cmd.replace("%player%", player.getName())
                        .replace("%amount%", String.valueOf(line.qty)), o.id);
            }
        }
        player.sendMessage(plugin.lang().get("store-delivered", "%id%", o.id));
        if (dropped) {
            player.sendMessage(plugin.lang().get("store-inv-full"));
        }
        plugin.sounds().play(player, "login-success");
    }

    private void runDeliveryCommand(String command, String orderId) {
        String cmd = command.startsWith("/") ? command.substring(1) : command;
        plugin.getLogger().info("Teslimat komutu (siparis " + orderId + "): " + cmd);
        Bukkit.getGlobalRegionScheduler().run(plugin, t -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
    }

    private ItemStack buildItem(Product.ItemSpec spec) {
        Material m = Material.matchMaterial(spec.material == null ? "" : spec.material);
        if (m == null || m.isAir()) {
            plugin.getLogger().warning("Gecersiz esya: " + spec.material);
            return null;
        }
        ItemStack stack = new ItemStack(m, Math.max(1, Math.min(spec.amount, m.getMaxStackSize())));
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        MiniMessage mm = MiniMessage.miniMessage();
        if (spec.name != null && !spec.name.isBlank()) {
            meta.displayName(mm.deserialize(spec.name).decoration(TextDecoration.ITALIC, false));
        }
        if (!spec.lore.isEmpty()) {
            List<Component> lore = new ArrayList<>();
            for (String l : spec.lore) {
                lore.add(mm.deserialize(l).decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lore);
        }
        for (Map.Entry<String, Integer> e : spec.enchants.entrySet()) {
            Enchantment ench = Enchantment.getByKey(NamespacedKey.minecraft(e.getKey().toLowerCase(Locale.ROOT)));
            if (ench == null) {
                plugin.getLogger().warning("Gecersiz buyu: " + e.getKey());
                continue;
            }
            meta.addEnchant(ench, e.getValue(), true);
        }
        if (spec.unbreakable) {
            meta.setUnbreakable(true);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    // ---------------------------------------------------------- admin bildirimi

    private void notifyAdminsNewCash(Order o) {
        plugin.getLogger().info("YENI ELDEN ODEME SIPARISI: " + o.id + " | " + o.playerName + " | "
                + o.summary() + " | " + o.total + " TL");
        Component msg = plugin.lang().get("store-admin-new-cash",
                "%player%", o.playerName, "%items%", o.summary(), "%total%", formatTl(o.total), "%id%", o.id);
        Bukkit.getGlobalRegionScheduler().run(plugin, t -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.isOp() || p.hasPermission("slogin.admin")) {
                    p.sendMessage(msg);
                    plugin.sounds().play(p, "confirm-needed");
                }
            }
        });
    }

    public static String formatTl(double v) {
        return String.format(Locale.US, "%.2f", v);
    }
}
