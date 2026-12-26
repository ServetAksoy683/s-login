package com.slogin.store;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;

import java.io.File;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Yonetici panelinden gelen urun/kategori verisini dogrular ve JSON'a cevirir. */
public class ProductEditor {

    public static final Set<String> ICONS = Set.of("box", "sword", "pick", "shield", "crown", "key", "land", "globe", "cube", "bell");
    public static final Pattern IMAGE_NAME = Pattern.compile("^[a-f0-9]{16}\\.(png|jpg|webp)$");
    private static final Pattern COLOR = Pattern.compile("^#[0-9a-fA-F]{6}$");
    private static final Pattern GROUP = Pattern.compile("^[A-Za-z0-9_\\-]{1,32}$");
    private static final Pattern ENCH = Pattern.compile("^[a-z_]{1,32}$");

    /** Konsoldan calistirilmasi tehlikeli oldugu icin urun komutlarinda YASAK ilk kelimeler. */
    private static final Set<String> BLOCKED = Set.of(
            "op", "deop", "stop", "restart", "reload", "rl", "ban", "ban-ip", "banip", "pardon", "pardon-ip",
            "whitelist", "execute", "save-off", "sstore", "slogin", "sregister", "spasswordreset", "schange", "sconfirm");

    private final ProductManager products;
    private final File imagesDir;
    private final boolean allowCommands;

    public ProductEditor(ProductManager products, boolean allowCommands) {
        this.products = products;
        this.imagesDir = products.imagesDir();
        this.allowCommands = allowCommands;
    }

    // ------------------------------------------------------------------ urun

    public Product parse(JsonObject b) throws StoreException {
        String id = str(b, "id").trim();
        Product existing = null;
        if (!id.isEmpty()) {
            existing = products.getAny(id);
            if (existing == null) {
                throw new StoreException(404, "NOT_FOUND", "Düzenlenecek ürün bulunamadı.");
            }
        }

        String name = str(b, "name").trim();
        if (name.length() < 2 || name.length() > 60) {
            throw new StoreException(400, "BAD_NAME", "Ürün adı 2-60 karakter olmalı.");
        }
        BigDecimal price;
        try {
            price = new BigDecimal(str(b, "price").replace(',', '.')).setScale(2, RoundingMode.HALF_UP);
        } catch (Exception e) {
            throw new StoreException(400, "BAD_PRICE", "Fiyat geçersiz.");
        }
        String currency = "coin".equals(str(b, "currency")) ? "coin" : "tl";
        BigDecimal maxPrice = new BigDecimal(currency.equals("coin") ? "100000000" : "100000");
        if (price.compareTo(new BigDecimal("0.01")) < 0 || price.compareTo(maxPrice) > 0) {
            throw new StoreException(400, "BAD_PRICE", "Fiyat 0,01 ile " + maxPrice.toPlainString() + " arasında olmalı.");
        }
        double altPrice = 0;
        String alt = str(b, "altPrice").replace(',', '.').trim();
        if (!alt.isEmpty()) {
            BigDecimal a;
            try {
                a = new BigDecimal(alt).setScale(2, RoundingMode.HALF_UP);
            } catch (Exception e) {
                throw new StoreException(400, "BAD_PRICE", "İkinci fiyat geçersiz.");
            }
            if (a.signum() < 0 || a.compareTo(new BigDecimal(currency.equals("coin") ? "100000" : "100000000")) > 0) {
                throw new StoreException(400, "BAD_PRICE", "İkinci fiyat geçersiz.");
            }
            altPrice = a.doubleValue();
        } else if (existing != null && !b.has("altPrice") && existing.currency.equals(currency)) {
            altPrice = existing.altPrice;
        }
        String category = str(b, "category").trim();
        if (products.getCategory(category) == null) {
            throw new StoreException(400, "BAD_CATEGORY", "Önce geçerli bir kategori seç.");
        }
        String shortDesc = limit(str(b, "short").trim(), 120, "Kısa açıklama en fazla 120 karakter.");
        String description = limit(str(b, "description").trim(), 1000, "Açıklama en fazla 1000 karakter.");

        List<String> details = new ArrayList<>();
        for (String line : strList(b, "details")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (t.length() > 120) throw new StoreException(400, "BAD_DETAIL", "Özellik satırı en fazla 120 karakter.");
            details.add(t);
        }
        if (details.size() > 12) {
            throw new StoreException(400, "BAD_DETAIL", "En fazla 12 özellik satırı olabilir.");
        }

        String icon = str(b, "icon");
        String color = str(b, "color");
        String image = str(b, "image").trim();
        if (!image.isEmpty() && (!IMAGE_NAME.matcher(image).matches() || !new File(imagesDir, image).isFile())) {
            throw new StoreException(400, "BAD_IMAGE", "Resim bulunamadı, tekrar yükle.");
        }
        String rank = str(b, "rank").trim();
        if (!rank.isEmpty() && !GROUP.matcher(rank).matches()) {
            throw new StoreException(400, "BAD_RANK", "Rütbe grubu sadece harf, rakam, _ ve - içerebilir.");
        }

        List<Product.ItemSpec> items = new ArrayList<>();
        if (b.has("items") && b.get("items").isJsonArray()) {
            for (JsonElement el : b.getAsJsonArray("items")) {
                items.add(parseItem(el.getAsJsonObject()));
            }
        }
        if (items.size() > 20) {
            throw new StoreException(400, "BAD_ITEMS", "En fazla 20 eşya eklenebilir.");
        }

        List<String> commands = new ArrayList<>();
        if (allowCommands) {
            for (String line : strList(b, "commands")) {
                String c = line.trim();
                if (c.isEmpty()) continue;
                commands.add(validateCommand(c));
            }
            if (commands.size() > 10) {
                throw new StoreException(400, "BAD_COMMAND", "En fazla 10 komut eklenebilir.");
            }
        } else if (existing != null) {
            commands.addAll(existing.commands); // yetkisiz duzenlemede mevcut komutlar korunur
        }

        if (items.isEmpty() && commands.isEmpty() && rank.isEmpty()) {
            throw new StoreException(400, "NO_DELIVERY", "Teslimat için en az bir eşya, komut ya da rütbe grubu ekle.");
        }

        Product p = new Product();
        p.id = existing != null ? existing.id : uniqueProductId(name);
        p.name = name;
        p.price = price.doubleValue();
        p.currency = currency;
        p.altPrice = altPrice;
        p.category = category;
        p.shortDesc = shortDesc;
        p.description = description;
        p.details = details;
        p.icon = ICONS.contains(icon) ? icon : "box";
        p.color = COLOR.matcher(color).matches() ? color : "#b5642a";
        p.featured = b.has("featured") && b.get("featured").getAsBoolean();
        p.enabled = !b.has("enabled") || b.get("enabled").getAsBoolean();
        p.image = image;
        p.rankGroup = rank;
        p.items = items;
        p.commands = commands;
        return p;
    }

    private Product.ItemSpec parseItem(JsonObject o) throws StoreException {
        Product.ItemSpec spec = new Product.ItemSpec();
        String mat = str(o, "material").trim().toUpperCase(Locale.ROOT);
        Material m = Material.matchMaterial(mat);
        if (m == null || m.isAir() || !m.isItem()) {
            throw new StoreException(400, "BAD_MATERIAL", "Geçersiz eşya adı: " + mat + " (örnek: DIAMOND_SWORD)");
        }
        spec.material = m.name();
        int amount;
        try {
            amount = o.has("amount") ? o.get("amount").getAsInt() : 1;
        } catch (Exception e) {
            amount = 1;
        }
        if (amount < 1 || amount > 64) {
            throw new StoreException(400, "BAD_AMOUNT", "Eşya adedi 1-64 arasında olmalı.");
        }
        spec.amount = amount;
        String name = str(o, "name").trim();
        spec.name = name.isEmpty() ? null : limit(name, 80, "Eşya adı en fazla 80 karakter.");
        if (o.has("lore") && o.get("lore").isJsonArray()) {
            for (JsonElement l : o.getAsJsonArray("lore")) {
                String t = l.getAsString();
                if (t.length() > 100) throw new StoreException(400, "BAD_LORE", "Açıklama satırı en fazla 100 karakter.");
                spec.lore.add(t);
            }
            if (spec.lore.size() > 5) {
                throw new StoreException(400, "BAD_LORE", "En fazla 5 açıklama satırı.");
            }
        }
        if (o.has("enchants") && o.get("enchants").isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("enchants").entrySet()) {
                String key = e.getKey().toLowerCase(Locale.ROOT);
                if (!ENCH.matcher(key).matches() || Enchantment.getByKey(NamespacedKey.minecraft(key)) == null) {
                    throw new StoreException(400, "BAD_ENCHANT", "Geçersiz büyü: " + key + " (örnek: efficiency, sharpness)");
                }
                int level = e.getValue().getAsInt();
                if (level < 1 || level > 10) {
                    throw new StoreException(400, "BAD_ENCHANT", "Büyü seviyesi 1-10 olmalı.");
                }
                spec.enchants.put(key, level);
            }
        }
        spec.unbreakable = o.has("unbreakable") && o.get("unbreakable").getAsBoolean();
        return spec;
    }

    private String validateCommand(String c) throws StoreException {
        String cmd = c.startsWith("/") ? c.substring(1).trim() : c;
        if (cmd.length() > 200 || cmd.contains("\n")) {
            throw new StoreException(400, "BAD_COMMAND", "Komut en fazla 200 karakter ve tek satır olmalı.");
        }
        String first = cmd.split("\\s+")[0].toLowerCase(Locale.ROOT);
        if (first.startsWith("minecraft:")) first = first.substring(10);
        if (BLOCKED.contains(first)) {
            throw new StoreException(400, "BLOCKED_COMMAND", "Bu komut güvenlik için yasak: " + first);
        }
        return cmd;
    }

    private String uniqueProductId(String name) {
        String base = slug(name, 30);
        if (base.isEmpty()) base = "urun";
        String id = base;
        int n = 2;
        while (products.getAny(id) != null) {
            id = base + "-" + n++;
        }
        return id;
    }

    public JsonObject toJson(Product p) {
        JsonObject o = new JsonObject();
        o.addProperty("id", p.id);
        o.addProperty("enabled", p.enabled);
        o.addProperty("category", p.category);
        o.addProperty("name", p.name);
        o.addProperty("price", p.price);
        o.addProperty("currency", p.currency);
        o.addProperty("altPrice", p.altPrice);
        o.addProperty("icon", p.icon);
        o.addProperty("color", p.color);
        o.addProperty("featured", p.featured);
        o.addProperty("short", p.shortDesc);
        o.addProperty("description", p.description);
        o.addProperty("image", p.image);
        o.addProperty("rank", p.rankGroup);
        JsonArray details = new JsonArray();
        for (String d : p.details) details.add(d);
        o.add("details", details);
        JsonArray items = new JsonArray();
        for (Product.ItemSpec i : p.items) {
            JsonObject io = new JsonObject();
            io.addProperty("material", i.material);
            io.addProperty("amount", i.amount);
            io.addProperty("name", i.name == null ? "" : i.name);
            JsonArray lore = new JsonArray();
            for (String l : i.lore) lore.add(l);
            io.add("lore", lore);
            JsonObject en = new JsonObject();
            for (Map.Entry<String, Integer> e : i.enchants.entrySet()) en.addProperty(e.getKey(), e.getValue());
            io.add("enchants", en);
            io.addProperty("unbreakable", i.unbreakable);
            items.add(io);
        }
        o.add("items", items);
        JsonArray cmds = new JsonArray();
        for (String c : p.commands) cmds.add(c);
        o.add("commands", cmds);
        return o;
    }

    // -------------------------------------------------------------- kategori

    public ProductManager.Category parseCategory(JsonObject b) throws StoreException {
        String key = str(b, "key").trim();
        ProductManager.Category existing = null;
        if (!key.isEmpty()) {
            existing = products.getCategory(key);
            if (existing == null) {
                throw new StoreException(404, "NOT_FOUND", "Düzenlenecek kategori bulunamadı.");
            }
        }
        String label = str(b, "label").trim();
        if (label.length() < 2 || label.length() > 30) {
            throw new StoreException(400, "BAD_LABEL", "Kategori adı 2-30 karakter olmalı.");
        }
        String image = str(b, "image").trim();
        if (!image.isEmpty() && (!IMAGE_NAME.matcher(image).matches() || !new File(imagesDir, image).isFile())) {
            throw new StoreException(400, "BAD_IMAGE", "Resim bulunamadı, tekrar yükle.");
        }
        ProductManager.Category c = new ProductManager.Category();
        if (existing != null) {
            c.key = existing.key;
        } else {
            String base = slug(label, 20);
            if (base.isEmpty()) base = "kategori";
            String k = base;
            int n = 2;
            while (products.getCategory(k) != null) {
                k = base + "-" + n++;
            }
            c.key = k;
        }
        c.label = label;
        c.icon = ICONS.contains(str(b, "icon")) ? str(b, "icon") : "box";
        c.image = image;
        return c;
    }

    public JsonObject categoryJson(ProductManager.Category c) {
        JsonObject o = new JsonObject();
        o.addProperty("key", c.key);
        o.addProperty("label", c.label);
        o.addProperty("icon", c.icon);
        o.addProperty("image", c.image == null ? "" : c.image);
        return o;
    }

    // ------------------------------------------------------------- yardimcilar

    public static String slug(String s, int max) {
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .replace('ı', 'i').replace('İ', 'i').toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return n.length() > max ? n.substring(0, max).replaceAll("-+$", "") : n;
    }

    private static String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    private static List<String> strList(JsonObject o, String key) {
        List<String> out = new ArrayList<>();
        if (o.has(key) && o.get(key).isJsonArray()) {
            for (JsonElement e : o.getAsJsonArray(key)) out.add(e.getAsString());
        }
        return out;
    }

    private static String limit(String s, int max, String message) throws StoreException {
        if (s.length() > max) throw new StoreException(400, "TOO_LONG", message);
        return s;
    }
}
