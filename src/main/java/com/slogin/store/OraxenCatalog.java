package com.slogin.store;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.slogin.SLogin;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Oraxen'in items/*.yml dosyalarini ve pack/pack.zip kaynak paketini CANLI okur.
 * Dosyalar degisince (tarih kontrolu) kendiliginden yeniden yuklenir; uygulama hep guncel modeli gorur.
 */
public class OraxenCatalog {

    public static class Item {
        public String id;
        public String file;
        public String name;
        public String material;
        public String slot = "";       // head | chest | legs | feet | ""
        public String equipment = "";  // zirh katman adi
        public String model = "";      // Pack.model (itemdef yoksa)
        public String texture = "";    // Pack.textures[0]
        public int color = -1;
        public List<String> lore = new ArrayList<>();
    }

    private static final Pattern SAFE = Pattern.compile("^assets/[a-z0-9_./\\-]+\\.png$");

    private final SLogin plugin;
    private Map<String, Item> items = new LinkedHashMap<>();
    private final Map<String, JsonObject> bundles = new LinkedHashMap<>();
    private long stamp = -1;
    private long checkedAt;

    public OraxenCatalog(SLogin plugin) {
        this.plugin = plugin;
    }

    private File root() {
        String p = plugin.getConfig().getString("store.oraxen-folder", "");
        if (p != null && !p.isBlank()) return new File(p);
        return new File(plugin.getDataFolder().getAbsoluteFile().getParentFile(), "Oraxen");
    }

    private File pack() {
        return new File(root(), "pack/pack.zip");
    }

    public boolean available() {
        return new File(root(), "items").isDirectory();
    }

    private long computeStamp() {
        long s = pack().lastModified() + pack().length();
        File[] fs = new File(root(), "items").listFiles();
        if (fs != null) {
            for (File f : fs) s = s * 31 + f.lastModified() + f.length();
        }
        return s;
    }

    public synchronized Map<String, Item> items() {
        long now = System.currentTimeMillis();
        if (stamp == -1 || now - checkedAt > 5000) {
            checkedAt = now;
            long s = computeStamp();
            if (s != stamp) {
                stamp = s;
                load();
            }
        }
        return items;
    }

    public synchronized long version() {
        items();
        return stamp;
    }

    private void load() {
        Map<String, Item> map = new LinkedHashMap<>();
        bundles.clear();
        File[] fs = new File(root(), "items").listFiles((d, n) -> n.endsWith(".yml"));
        if (fs != null) {
            java.util.Arrays.sort(fs);
            for (File f : fs) {
                try {
                    YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
                    for (String id : y.getKeys(false)) {
                        ConfigurationSection s = y.getConfigurationSection(id);
                        if (s != null) map.put(id, parse(id, f.getName(), s));
                    }
                } catch (Exception e) {
                    plugin.getLogger().warning("Oraxen dosyasi okunamadi " + f.getName() + ": " + e.getMessage());
                }
            }
        }
        items = map;
    }

    private Item parse(String id, String file, ConfigurationSection s) {
        Item it = new Item();
        it.id = id;
        it.file = file;
        String name = s.getString("itemname", s.getString("displayname", id));
        it.name = strip(name);
        it.material = s.getString("material", "PAPER").toUpperCase(Locale.ROOT);
        for (String l : s.getStringList("lore")) it.lore.add(strip(l));
        it.model = s.getString("Pack.model", "");
        List<String> tx = s.getStringList("Pack.textures");
        it.texture = !tx.isEmpty() ? tx.get(0) : s.getString("Pack.texture", "");
        String color = s.getString("color", "");
        if (color.contains(",")) {
            String[] c = color.split(",");
            try {
                it.color = (Integer.parseInt(c[0].trim()) << 16) | (Integer.parseInt(c[1].trim()) << 8) | Integer.parseInt(c[2].trim());
            } catch (Exception ignored) {
            }
        }
        String slot = s.getString("Components.equippable.slot", "").toUpperCase(Locale.ROOT);
        String probe = slot + "_" + it.material + "_" + id.toUpperCase(Locale.ROOT);
        if (slot.equals("HEAD") || it.material.endsWith("_HELMET") || id.endsWith("_helmet")) it.slot = "head";
        else if (slot.equals("CHEST") || it.material.endsWith("_CHESTPLATE") || id.endsWith("_chestplate")) it.slot = "chest";
        else if (slot.equals("LEGS") || probe.endsWith("_LEGGINGS")) it.slot = "legs";
        else if (slot.equals("FEET") || probe.endsWith("_BOOTS")) it.slot = "feet";
        String eq = s.getString("Components.equippable.model", "");
        if (!eq.isEmpty()) {
            it.equipment = eq;
        } else if (!it.slot.isEmpty() && id.matches(".+_(helmet|helm|chestplate|leggings|boots)$")) {
            it.equipment = "oraxen:" + id.replaceAll("_(helmet|helm|chestplate|leggings|boots)$", "");
        }
        return it;
    }

    static String strip(String s) {
        return s == null ? "" : s.replaceAll("<[^>]*>", "").replaceAll("[§&][0-9a-fk-orx]", "").trim();
    }

    // ------------------------------------------------------------------ model paketi

    private static String[] ns(String ref) {
        int i = ref.indexOf(':');
        return i < 0 ? new String[]{"minecraft", ref} : new String[]{ref.substring(0, i), ref.substring(i + 1)};
    }

    private JsonObject readJson(ZipFile z, String path) {
        ZipEntry e = z.getEntry(path);
        if (e == null) return null; // boyut alani guvenilmez (korumali paket)
        try (InputStream in = z.getInputStream(e)) {
            byte[] b = in.readNBytes(4_000_000);
            return JsonParser.parseString(new String(b, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception ex) {
            return null;
        }
    }

    /** 1.21.4 item tanimindaki ilk model referansini bulur (yay/olta gibi kosullu tanimlar icin de). */
    private String findModel(JsonElement el, int depth) {
        if (el == null || depth > 8) return null;
        if (el.isJsonObject()) {
            JsonObject o = el.getAsJsonObject();
            if (o.has("type") && o.get("type").getAsString().endsWith("model") && o.has("model")
                    && o.get("model").isJsonPrimitive()) {
                return o.get("model").getAsString();
            }
            for (String k : new String[]{"fallback", "on_false", "model", "cases", "entries", "models", "on_true"}) {
                if (o.has(k)) {
                    String r = findModel(o.get(k), depth + 1);
                    if (r != null) return r;
                }
            }
        } else if (el.isJsonArray()) {
            for (JsonElement c : el.getAsJsonArray()) {
                String r = findModel(c, depth + 1);
                if (r != null) return r;
            }
        }
        return null;
    }

    private String texPath(ZipFile z, String ref) {
        String[] r = ns(ref);
        String p = "assets/" + r[0] + "/textures/" + r[1] + (r[1].endsWith(".png") ? "" : ".png");
        return z.getEntry(p) != null ? p : null;
    }

    /** Bir esya icin 3D gosterim paketi: elements + texture yollari, sprite, zirh katmanlari. */
    public synchronized JsonObject bundle(String id) {
        Item it = items().get(id);
        if (it == null) return null;
        JsonObject cached = bundles.get(id);
        if (cached != null) return cached;
        JsonObject out = new JsonObject();
        out.addProperty("id", id);
        out.addProperty("name", it.name);
        out.addProperty("slot", it.slot);
        if (it.color >= 0) out.addProperty("color", it.color);
        JsonArray lore = new JsonArray();
        for (String l : it.lore) if (!l.isEmpty()) lore.add(l);
        out.add("lore", lore);
        if (pack().isFile()) {
            try (ZipFile z = new ZipFile(pack())) {
                fillModel(z, it, out);
                fillArmor(z, it, out);
            } catch (Exception e) {
                plugin.getLogger().warning("Oraxen paketi okunamadi (" + id + "): " + e.getMessage());
            }
        }
        bundles.put(id, out);
        return out;
    }

    private void fillArmor(ZipFile z, Item it, JsonObject out) {
        if (it.slot.isEmpty() || it.equipment.isEmpty()) return;
        String[] r = ns(it.equipment);
        JsonObject eq = readJson(z, "assets/" + r[0] + "/equipment/" + r[1] + ".json");
        if (eq == null || !eq.has("layers")) return;
        String layer = it.slot.equals("legs") ? "humanoid_leggings" : "humanoid";
        JsonObject layers = eq.getAsJsonObject("layers");
        if (!layers.has(layer)) return;
        for (JsonElement el : layers.getAsJsonArray(layer)) {
            String[] t = ns(el.getAsJsonObject().get("texture").getAsString());
            String p = "assets/" + t[0] + "/textures/entity/equipment/" + layer + "/" + t[1] + ".png";
            if (z.getEntry(p) != null) {
                out.addProperty("armor", p);
                return;
            }
        }
    }

    private void fillModel(ZipFile z, Item it, JsonObject out) {
        String modelRef = null;
        JsonObject def = readJson(z, "assets/oraxen/items/" + it.id + ".json");
        if (def != null && def.has("model")) modelRef = findModel(def.get("model"), 0);
        if (modelRef == null && !it.model.isEmpty()) modelRef = it.model;

        Map<String, String> textures = new LinkedHashMap<>();
        JsonArray elements = null;
        JsonObject display = null;
        String ref = modelRef;
        for (int i = 0; ref != null && i < 6; i++) {
            String[] r = ns(ref);
            JsonObject m = readJson(z, "assets/" + r[0] + "/models/" + r[1] + ".json");
            if (m == null) break;
            if (m.has("textures")) {
                for (Map.Entry<String, JsonElement> e : m.getAsJsonObject("textures").entrySet()) {
                    if (e.getValue().isJsonPrimitive()) textures.putIfAbsent(e.getKey(), e.getValue().getAsString());
                }
            }
            if (elements == null && m.has("elements")) elements = m.getAsJsonArray("elements");
            if (display == null && m.has("display")) display = m.getAsJsonObject("display");
            ref = m.has("parent") ? m.get("parent").getAsString() : null;
        }

        if (elements != null && elements.size() > 0 && elements.size() <= 1200) {
            JsonObject tex = new JsonObject();
            for (String key : textures.keySet()) {
                String v = textures.get(key);
                for (int i = 0; v != null && v.startsWith("#") && i < 5; i++) v = textures.get(v.substring(1));
                String p = v == null ? null : texPath(z, v);
                if (p != null) tex.addProperty(key, p);
            }
            out.add("elements", elements);
            out.add("textures", tex);
            if (display != null) out.add("display", display);
            return;
        }
        // duz (2D) esya
        String layer = textures.containsKey("layer0") ? textures.get("layer0") : it.texture;
        if (layer == null || layer.isEmpty()) layer = modelRef;
        if (layer != null && !layer.isEmpty()) {
            String p = texPath(z, layer.replaceAll("\\.png$", ""));
            if (p != null) out.addProperty("sprite", p);
        }
    }

    public byte[] texture(String path) throws Exception {
        if (path == null || !SAFE.matcher(path).matches() || path.contains("..") || !pack().isFile()) return null;
        try (ZipFile z = new ZipFile(pack())) {
            ZipEntry e = z.getEntry(path);
            if (e == null) return null;
            try (InputStream in = z.getInputStream(e)) {
                byte[] b = in.readNBytes(3_000_001);
                return b.length > 3_000_000 ? null : b;
            }
        }
    }

    public List<String> idsOfFile(String file) {
        List<String> out = new ArrayList<>();
        for (Item it : items().values()) if (it.file.equals(file)) out.add(it.id);
        return out;
    }

}
