package com.slogin.store;

import com.slogin.SLogin;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * products.yml: urunler, kategoriler, dunyalar, haberler. Uygulamadaki yonetici paneli de bu dosyayi gunceller.
 * Okuyucu thread'ler (HTTP) icin harita/listeler her degisiklikte KOPYALANIP degistirilir (copy-on-write).
 */
public class ProductManager {

    public static class Category {
        public String key;
        public String label;
        public String icon = "box";
        public String image = "";
    }

    private final SLogin plugin;
    private final File file;
    private volatile Map<String, Product> products = new LinkedHashMap<>();
    private volatile List<Category> categories = new ArrayList<>();
    private volatile List<Map<String, Object>> worlds = new ArrayList<>();
    private volatile List<Map<String, Object>> news = new ArrayList<>();

    public ProductManager(SLogin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "products.yml");
    }

    public File imagesDir() {
        File d = new File(plugin.getDataFolder(), "store-images");
        d.mkdirs();
        return d;
    }

    public synchronized void load() {
        if (!file.exists()) {
            plugin.saveResource("products.yml", false);
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);

        List<Category> cats = new ArrayList<>();
        ConfigurationSection cs = y.getConfigurationSection("categories");
        if (cs != null) {
            for (String key : cs.getKeys(false)) {
                Category c = new Category();
                c.key = key;
                c.label = cs.getString(key + ".label", key);
                c.icon = cs.getString(key + ".icon", "box");
                c.image = cs.getString(key + ".image", "");
                cats.add(c);
            }
        }

        Map<String, Product> map = new LinkedHashMap<>();
        ConfigurationSection ps = y.getConfigurationSection("products");
        if (ps != null) {
            for (String id : ps.getKeys(false)) {
                ConfigurationSection s = ps.getConfigurationSection(id);
                if (s == null) continue;
                Product p = new Product();
                p.id = id;
                p.enabled = s.getBoolean("enabled", true);
                p.category = s.getString("category", "smp");
                p.name = s.getString("name", id);
                p.price = s.getDouble("price", 0);
                p.icon = s.getString("icon", "box");
                p.color = s.getString("color", "#b5642a");
                p.shortDesc = s.getString("short", "");
                p.description = s.getString("description", "");
                p.details = s.getStringList("details");
                p.featured = s.getBoolean("featured", false);
                p.image = s.getString("image", "");
                p.currency = "coin".equals(s.getString("currency", "tl")) ? "coin" : "tl";
                p.rankGroup = s.getString("rank", "");
                p.altPrice = Math.max(0, s.getDouble("alt-price", 0));
                p.commands = s.getStringList("commands");

                for (Map<?, ?> raw : s.getMapList("items")) {
                    Product.ItemSpec spec = new Product.ItemSpec();
                    spec.material = String.valueOf(raw.get("material"));
                    Object amount = raw.get("amount");
                    spec.amount = amount instanceof Number ? ((Number) amount).intValue() : 1;
                    Object name = raw.get("name");
                    spec.name = name == null ? null : String.valueOf(name);
                    Object lore = raw.get("lore");
                    if (lore instanceof List<?>) {
                        for (Object l : (List<?>) lore) spec.lore.add(String.valueOf(l));
                    }
                    Object enchants = raw.get("enchants");
                    if (enchants instanceof Map<?, ?>) {
                        for (Map.Entry<?, ?> e : ((Map<?, ?>) enchants).entrySet()) {
                            if (e.getValue() instanceof Number) {
                                spec.enchants.put(String.valueOf(e.getKey()), ((Number) e.getValue()).intValue());
                            }
                        }
                    }
                    spec.unbreakable = Boolean.TRUE.equals(raw.get("unbreakable"));
                    p.items.add(spec);
                }

                if (p.items.isEmpty() && p.commands.isEmpty() && p.rankGroup.isEmpty()) {
                    if (p.enabled) {
                        plugin.getLogger().warning("Urun '" + id + "' icin teslimat (esya/rutbe/komut) yok, devre disi birakildi.");
                    }
                    p.enabled = false;
                }
                map.put(id, p);
            }
        }

        List<Map<String, Object>> w = new ArrayList<>();
        for (Map<?, ?> raw : y.getMapList("worlds")) {
            w.add(toStringMap(raw));
        }
        List<Map<String, Object>> n = new ArrayList<>();
        for (Map<?, ?> raw : y.getMapList("news")) {
            n.add(toStringMap(raw));
        }

        this.categories = cats;
        this.products = map;
        this.worlds = w;
        this.news = n;
        plugin.getLogger().info("Magaza: " + map.values().stream().filter(p -> p.enabled).count() + " aktif urun yuklendi.");
    }

    /** Mevcut durumu products.yml'ye yazar (yorum satirlari korunmaz). */
    public synchronized void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.options().setHeader(List.of(
                "Wild MC Store - urunler. Uygulamadaki yonetici paneli bu dosyayi otomatik gunceller.",
                "Elle duzenlersen: /sstore reload",
                "icon: land crown shield key box sword pick globe cube bell"));

        for (Category c : categories) {
            String p = "categories." + c.key;
            y.set(p + ".label", c.label);
            y.set(p + ".icon", c.icon);
            if (c.image != null && !c.image.isEmpty()) y.set(p + ".image", c.image);
        }
        y.set("worlds", worlds);
        y.set("news", news);

        for (Product p : products.values()) {
            String path = "products." + p.id;
            y.set(path + ".enabled", p.enabled);
            y.set(path + ".category", p.category);
            y.set(path + ".name", p.name);
            y.set(path + ".price", p.price);
            y.set(path + ".icon", p.icon);
            y.set(path + ".color", p.color);
            y.set(path + ".featured", p.featured);
            y.set(path + ".currency", p.currency);
            if (p.altPrice > 0) y.set(path + ".alt-price", p.altPrice);
            y.set(path + ".short", p.shortDesc);
            y.set(path + ".description", p.description);
            y.set(path + ".details", p.details);
            if (p.image != null && !p.image.isEmpty()) y.set(path + ".image", p.image);
            if (p.rankGroup != null && !p.rankGroup.isEmpty()) y.set(path + ".rank", p.rankGroup);
            if (!p.commands.isEmpty()) y.set(path + ".commands", p.commands);

            List<Map<String, Object>> items = new ArrayList<>();
            for (Product.ItemSpec i : p.items) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("material", i.material);
                m.put("amount", i.amount);
                if (i.name != null && !i.name.isBlank()) m.put("name", i.name);
                if (!i.lore.isEmpty()) m.put("lore", i.lore);
                if (!i.enchants.isEmpty()) m.put("enchants", new LinkedHashMap<>(i.enchants));
                if (i.unbreakable) m.put("unbreakable", true);
                items.add(m);
            }
            if (!items.isEmpty()) y.set(path + ".items", items);
        }

        try {
            plugin.getDataFolder().mkdirs();
            y.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("products.yml kaydedilemedi: " + e.getMessage());
        }
    }

    public synchronized void upsertProduct(Product p) {
        Map<String, Product> copy = new LinkedHashMap<>(products);
        copy.put(p.id, p);
        products = copy;
        save();
    }

    public synchronized Product deleteProduct(String id) {
        Map<String, Product> copy = new LinkedHashMap<>(products);
        Product removed = copy.remove(id);
        if (removed != null) {
            products = copy;
            save();
        }
        return removed;
    }

    public synchronized void upsertCategory(Category c) {
        List<Category> copy = new ArrayList<>(categories);
        boolean replaced = false;
        for (int i = 0; i < copy.size(); i++) {
            if (copy.get(i).key.equals(c.key)) {
                copy.set(i, c);
                replaced = true;
            }
        }
        if (!replaced) {
            copy.add(c);
        }
        categories = copy;
        save();
    }

    /** Kategoride urun varsa silinmez (false). */
    public synchronized boolean deleteCategory(String key) {
        for (Product p : products.values()) {
            if (p.category.equals(key)) return false;
        }
        List<Category> copy = new ArrayList<>(categories);
        copy.removeIf(c -> c.key.equals(key));
        categories = copy;
        save();
        return true;
    }

    private Map<String, Object> toStringMap(Map<?, ?> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet()) {
            out.put(String.valueOf(e.getKey()), e.getValue());
        }
        return out;
    }

    public Product getActive(String id) {
        Product p = products.get(id);
        return p != null && p.enabled ? p : null;
    }

    public Product getAny(String id) {
        return products.get(id);
    }

    public Category getCategory(String key) {
        for (Category c : categories) {
            if (c.key.equals(key)) return c;
        }
        return null;
    }

    public List<Product> activeProducts() {
        List<Product> out = new ArrayList<>();
        for (Product p : products.values()) {
            if (p.enabled) out.add(p);
        }
        return out;
    }

    public List<Product> allProducts() {
        return new ArrayList<>(products.values());
    }

    public List<Category> categories() {
        return categories;
    }

    public List<Map<String, Object>> worlds() {
        return worlds;
    }

    public List<Map<String, Object>> news() {
        return news;
    }

    /**
     * Ayni kategoride ayni isimli TL ve bakiye ilanlarini tek ilanda birlestirir.
     * Bakiye ilani silinmez, pasife alinir. Teslimat TL ilanininkidir.
     */
    public synchronized int mergeDuplicates() {
        int n = 0;
        for (Product a : products.values()) {
            if (!a.enabled || !a.currency.equals("tl") || a.altPrice > 0) continue;
            for (Product b : products.values()) {
                if (b.enabled && b.currency.equals("coin") && b.category.equals(a.category)
                        && b.name.trim().equalsIgnoreCase(a.name.trim())) {
                    a.altPrice = b.price;
                    b.enabled = false;
                    n++;
                    break;
                }
            }
        }
        if (n > 0) save();
        return n;
    }
}
