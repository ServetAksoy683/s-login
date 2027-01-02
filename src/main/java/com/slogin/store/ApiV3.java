package com.slogin.store;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.slogin.SLogin;
import com.sun.net.httpserver.HttpExchange;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.io.File;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** V3 uc noktalari: tema, duyurular, hikayeler, 2FA, gunluk giris, battlepass, koleksiyon, asistan. */
class ApiV3 {

    static final String[] QUESTIONS = {
            "En sevdiğim Minecraft YouTuber'ı?", "En sevdiğim Minecraft yaratığı?", "En sevdiğim Minecraft biyomu?",
            "Minecraft'ta ilk evimi neyden yaptım?", "İlk evcil hayvanımın adı?", "En sevdiğim süper kahraman?",
            "En sevdiğim çizgi film?", "En sevdiğim yemek?", "En sevdiğim film?", "En sevdiğim futbol takımı?",
            "İlk öğretmenimin adı?", "Doğduğum şehir?", "Çocukluk lakabım?", "En sevdiğim oyun (Minecraft dışında)?",
            "En sevdiğim renk?"};
    private static final List<String> THEMES = List.of("normal", "newyear", "winter", "halloween");
    static final Pattern MEDIA_NAME = Pattern.compile("^[a-f0-9]{16}\\.(png|jpg|gif|webp|mp4|webm)$");
    private static final ZoneId ZONE = ZoneId.of("Europe/Istanbul");

    private static class Ticket {
        ApiServer.Session session;
        long expires;
        int tries;
    }

    private final SLogin plugin;
    private final StoreService store;
    private final ApiServer api;
    private final AppData data;
    private final OraxenCatalog oraxen;
    private final BattlePass battlePass;
    private final Assistant assistant;
    final ApiSocial social;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final Object claimLock = new Object();

    ApiV3(SLogin plugin, StoreService store, ApiServer api) {
        this.plugin = plugin;
        this.store = store;
        this.api = api;
        this.data = store.data();
        this.oraxen = new OraxenCatalog(plugin);
        this.battlePass = new BattlePass(plugin);
        this.assistant = new Assistant(plugin, store);
        this.social = new ApiSocial(plugin, store, api);
    }

    boolean route(HttpExchange ex, String method, String path) throws Exception {
        if (social.route(ex, method, path)) return true;
        boolean get = method.equals("GET"), post = method.equals("POST");
        if (get && path.equals("/api/feed")) {
            api.auth(ex);
            api.sendJson(ex, 200, feed(false));
        } else if (get && path.equals("/api/admin/feed")) {
            api.adminAuth(ex);
            api.sendJson(ex, 200, feed(true));
        } else if (post && path.equals("/api/admin/popups")) {
            api.adminAuth(ex);
            savePopup(ex);
        } else if (post && path.equals("/api/admin/stories")) {
            api.adminAuth(ex);
            saveStory(ex);
        } else if (post && path.matches("/api/admin/(popups|stories)/[a-f0-9]+/delete")) {
            api.adminAuth(ex);
            String[] s = path.split("/");
            deleteEntry(s[3], s[4]);
            ok(ex);
        } else if (post && path.equals("/api/admin/media")) {
            api.adminAuth(ex);
            uploadMedia(ex);
        } else if (get && path.startsWith("/media/")) {
            serveMedia(ex, path.substring(7));
        } else if (post && path.equals("/api/admin/theme")) {
            api.adminAuth(ex);
            JsonObject b = api.body(ex);
            String t = api.str(b, "theme");
            if (!THEMES.contains(t)) throw new StoreException(400, "BAD_THEME", "Bilinmeyen tema.");
            synchronized (data) {
                data.put("theme", t);
                data.put("effects", b.has("effects") && !b.get("effects").getAsBoolean() ? "off" : "on");
                data.save();
            }
            ok(ex);
        } else if (get && path.equals("/api/2fa")) {
            ApiServer.Session s = api.auth(ex);
            twofaStatus(ex, s);
        } else if (post && path.equals("/api/2fa")) {
            ApiServer.Session s = api.auth(ex);
            twofaSave(ex, s);
        } else if (post && path.equals("/api/login/2fa")) {
            twofaLogin(ex);
        } else if (get && path.equals("/api/players")) {
            ApiServer.Session s = api.auth(ex);
            players(ex, s);
        } else if (post && path.equals("/api/admin/orders-clear")) {
            api.adminAuth(ex);
            clearOrders(ex);
        } else if (post && path.equals("/api/admin/merge-products")) {
            api.adminAuth(ex);
            JsonObject o = new JsonObject();
            o.addProperty("merged", store.products().mergeDuplicates());
            api.sendJson(ex, 200, o);
        } else if (get && path.equals("/api/daily")) {
            ApiServer.Session s = api.auth(ex);
            api.sendJson(ex, 200, daily(s.uuid()));
        } else if (post && path.equals("/api/daily/claim")) {
            ApiServer.Session s = api.auth(ex);
            dailyClaim(ex, s);
        } else if (get && path.equals("/api/battlepass")) {
            ApiServer.Session s = api.auth(ex);
            battlepass(ex, s);
        } else if (post && path.equals("/api/battlepass/claim")) {
            ApiServer.Session s = api.auth(ex);
            battlepassClaim(ex, s);
        } else if (get && path.equals("/api/collection")) {
            ApiServer.Session s = api.auth(ex);
            api.sendJson(ex, 200, collection(s, store.isAdmin(s.uuid(), s.name())));
        } else if (post && path.equals("/api/admin/collection")) {
            api.adminAuth(ex);
            hide(ex);
        } else if (get && path.startsWith("/api/oraxen/item/")) {
            JsonObject b = oraxen.bundle(path.substring("/api/oraxen/item/".length()));
            if (b == null) throw new StoreException(404, "NOT_FOUND", "Eşya bulunamadı.");
            api.sendJson(ex, 200, b);
        } else if (get && path.equals("/api/oraxen/tex")) {
            byte[] png = oraxen.texture(api.queryParam(ex, "p", ""));
            if (png == null) throw new StoreException(404, "NOT_FOUND", "Bulunamadı.");
            ex.getResponseHeaders().set("Content-Type", "image/png");
            ex.getResponseHeaders().set("Cache-Control", "public, max-age=30");
            ex.sendResponseHeaders(200, png.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(png);
            }
        } else if (post && path.equals("/api/chat")) {
            ApiServer.Session s = api.auth(ex);
            JsonObject b = api.body(ex, 200_000);
            JsonArray h = b.has("messages") && b.get("messages").isJsonArray() ? b.getAsJsonArray("messages") : new JsonArray();
            JsonObject o = new JsonObject();
            cartActions(o, assistant.reply(s.uuid(), s.name(), h));
            api.sendJson(ex, 200, o);
        } else {
            return false;
        }
        return true;
    }

    private static final Pattern CART_TAG = Pattern.compile("\\[\\[SEPET:([^\\]]*)\\]\\]");

    /** Asistanin [[SEPET:id*adet]] etiketini onay butonlarina cevirir; sadece satistaki urunler kabul edilir. */
    private void cartActions(JsonObject out, String reply) {
        java.util.Map<String, Integer> want = new java.util.LinkedHashMap<>();
        java.util.regex.Matcher m = CART_TAG.matcher(reply);
        int max = plugin.getConfig().getInt("store.max-qty", 10);
        while (m.find()) {
            for (String part : m.group(1).split(",")) {
                String[] p = part.split("\\*");
                String id = p[0].trim();
                if (store.products().getActive(id) == null || want.size() >= 10) continue;
                int qty = 1;
                try {
                    if (p.length > 1) qty = Integer.parseInt(p[1].trim());
                } catch (NumberFormatException ignored) {
                }
                want.put(id, Math.max(1, Math.min(max, qty)));
            }
        }
        String text = CART_TAG.matcher(reply).replaceAll("").strip();
        out.addProperty("reply", text.isEmpty() ? "Aşağıdan kontrol edip onaylayabilirsin." : text);
        JsonArray items = new JsonArray();
        want.forEach((id, qty) -> {
            JsonObject i = new JsonObject();
            i.addProperty("id", id);
            i.addProperty("qty", qty);
            items.add(i);
        });
        out.add("cart", items);
    }

    private void ok(HttpExchange ex) throws Exception {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        api.sendJson(ex, 200, o);
    }

    private String hex(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /** /api/info icine eklenen V3 alanlari. */
    void info(JsonObject o) {
        o.addProperty("theme", data.str("theme", "newyear"));
        o.addProperty("effects", !"off".equals(data.str("effects", "on")));
        o.addProperty("ai", assistant.enabled());
        o.addProperty("battlepass", battlePass.available());
        o.addProperty("collection", oraxen.available());
        o.addProperty("daily", dailyConfig().getBoolean("enabled", true));
        JsonObject app = new JsonObject();
        app.addProperty("version", plugin.getConfig().getString("store.app.version", "3.3.0"));
        app.addProperty("force", plugin.getConfig().getBoolean("store.app.force-update", true));
        app.addProperty("windows", plugin.getConfig().getString("store.app.windows-url", ""));
        app.addProperty("android", plugin.getConfig().getString("store.app.android-url", ""));
        app.addProperty("notes", plugin.getConfig().getString("store.app.notes", ""));
        o.add("app", app);
    }

    // ------------------------------------------------------------ duyuru / hikaye

    private JsonObject feed(boolean admin) {
        JsonObject out = new JsonObject();
        long now = System.currentTimeMillis();
        synchronized (data) {
            for (String key : new String[]{"popups", "stories"}) {
                JsonArray a = new JsonArray();
                for (JsonElement el : data.arr(key)) {
                    JsonObject o = el.getAsJsonObject();
                    boolean live = !o.has("active") || o.get("active").getAsBoolean();
                    long until = o.has("until") ? o.get("until").getAsLong() : 0;
                    if (admin || (live && (until == 0 || until > now))) a.add(o.deepCopy());
                }
                out.add(key, a);
            }
        }
        return out;
    }

    private String media(JsonObject b, String key) throws StoreException {
        String m = api.str(b, key).trim();
        if (!m.isEmpty() && (!MEDIA_NAME.matcher(m).matches() || !new File(mediaDir(), m).isFile())) {
            throw new StoreException(400, "BAD_MEDIA", "Dosya bulunamadı, tekrar yükle.");
        }
        return m;
    }

    private String text(JsonObject b, String key, int max) throws StoreException {
        String s = api.str(b, key).trim();
        if (s.length() > max) throw new StoreException(400, "TOO_LONG", "Metin çok uzun (en fazla " + max + ").");
        return s;
    }

    private void savePopup(HttpExchange ex) throws Exception {
        JsonObject b = api.body(ex);
        String id = api.str(b, "id");
        JsonObject o = new JsonObject();
        String type = api.str(b, "type");
        o.addProperty("type", List.of("news", "event", "update").contains(type) ? type : "news");
        String title = text(b, "title", 80);
        if (title.isEmpty()) throw new StoreException(400, "BAD_TITLE", "Başlık gerekli.");
        o.addProperty("title", title);
        o.addProperty("text", text(b, "text", 2000));
        o.addProperty("image", media(b, "image"));
        o.addProperty("button", text(b, "button", 30));
        String target = api.str(b, "target");
        o.addProperty("target", List.of("home", "battlepass", "daily", "collection", "assistant").contains(target) ? target : "");
        o.addProperty("popup", !b.has("popup") || b.get("popup").getAsBoolean());
        o.addProperty("always", b.has("always") && b.get("always").getAsBoolean());
        o.addProperty("active", !b.has("active") || b.get("active").getAsBoolean());
        upsert("popups", id, o, 100);
        ok(ex);
    }

    private void saveStory(HttpExchange ex) throws Exception {
        JsonObject b = api.body(ex);
        String id = api.str(b, "id");
        JsonObject o = new JsonObject();
        String m = media(b, "media");
        if (m.isEmpty()) throw new StoreException(400, "BAD_MEDIA", "Görsel ya da video seç.");
        o.addProperty("media", m);
        o.addProperty("title", text(b, "title", 30));
        o.addProperty("caption", text(b, "caption", 300));
        o.addProperty("active", !b.has("active") || b.get("active").getAsBoolean());
        int hours = b.has("hours") ? Math.max(0, Math.min(24 * 60, b.get("hours").getAsInt())) : 24;
        o.addProperty("hours", hours);
        o.addProperty("until", hours == 0 ? 0 : System.currentTimeMillis() + hours * 3_600_000L);
        upsert("stories", id, o, 60);
        ok(ex);
    }

    private void upsert(String key, String id, JsonObject o, int max) throws StoreException {
        synchronized (data) {
            JsonArray a = data.arr(key);
            JsonArray next = new JsonArray();
            boolean found = false;
            for (JsonElement el : a) {
                JsonObject old = el.getAsJsonObject();
                if (old.get("id").getAsString().equals(id)) {
                    o.addProperty("id", id);
                    o.addProperty("created", old.get("created").getAsLong());
                    next.add(o);
                    found = true;
                } else {
                    next.add(old);
                }
            }
            if (!found) {
                if (a.size() >= max) throw new StoreException(400, "TOO_MANY", "Çok fazla kayıt var, eskileri sil.");
                o.addProperty("id", hex(6));
                o.addProperty("created", System.currentTimeMillis());
                next.add(o);
            }
            data.set(key, next);
            data.save();
        }
    }

    private void deleteEntry(String key, String id) {
        synchronized (data) {
            JsonArray next = new JsonArray();
            String file = "";
            for (JsonElement el : data.arr(key)) {
                JsonObject o = el.getAsJsonObject();
                if (o.get("id").getAsString().equals(id)) {
                    file = o.has("media") ? o.get("media").getAsString() : o.get("image").getAsString();
                } else {
                    next.add(o);
                }
            }
            data.set(key, next);
            data.save();
            if (MEDIA_NAME.matcher(file).matches()) new File(mediaDir(), file).delete();
        }
    }

    private File mediaDir() {
        File d = new File(plugin.getDataFolder(), "store-media");
        d.mkdirs();
        return d;
    }

    private void uploadMedia(HttpExchange ex) throws Exception {
        int max = plugin.getConfig().getInt("store.max-media-mb", 30) * 1024 * 1024;
        File[] existing = mediaDir().listFiles();
        if (existing != null && existing.length >= 200) {
            throw new StoreException(400, "TOO_MANY", "Çok fazla dosya var, eski hikaye ve duyuruları sil.");
        }
        byte[] bytes = ex.getRequestBody().readNBytes(max + 1);
        if (bytes.length > max) throw new StoreException(413, "TOO_LARGE", "Dosya çok büyük (en fazla " + max / 1048576 + " MB).");
        String ext = mediaExt(bytes);
        if (ext == null) throw new StoreException(400, "BAD_MEDIA", "Sadece PNG, JPG, GIF, WEBP, MP4 ya da WEBM yüklenebilir.");
        String name = hex(8) + "." + ext;
        Files.write(new File(mediaDir(), name).toPath(), bytes);
        JsonObject o = new JsonObject();
        o.addProperty("media", name);
        api.sendJson(ex, 200, o);
    }

    private static String mediaExt(byte[] b) {
        if (b.length < 12) return null;
        if ((b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) return "jpg";
        if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return "gif";
        if (b[0] == 'R' && b[1] == 'I' && b[8] == 'W' && b[9] == 'E') return "webp";
        if (b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p') return "mp4";
        if ((b[0] & 0xFF) == 0x1A && b[1] == 0x45 && (b[2] & 0xFF) == 0xDF) return "webm";
        return null;
    }

    /** Video ileri sarma icin Range destekli dosya sunumu. */
    private void serveMedia(HttpExchange ex, String name) throws Exception {
        File f = new File(mediaDir(), name);
        if (!MEDIA_NAME.matcher(name).matches() || !f.isFile()) throw new StoreException(404, "NOT_FOUND", "Bulunamadı.");
        String ext = name.substring(name.indexOf('.') + 1);
        String type = ext.equals("mp4") || ext.equals("webm") ? "video/" + ext : "image/" + (ext.equals("jpg") ? "jpeg" : ext);
        long len = f.length(), from = 0, to = len - 1;
        String range = ex.getRequestHeaders().getFirst("Range");
        boolean partial = false;
        if (range != null && range.matches("bytes=\\d*-\\d*")) {
            String[] p = range.substring(6).split("-", -1);
            if (!p[0].isEmpty()) {
                from = Long.parseLong(p[0]);
                if (!p[1].isEmpty()) to = Math.min(to, Long.parseLong(p[1]));
            } else if (!p[1].isEmpty()) {
                from = Math.max(0, len - Long.parseLong(p[1]));
            }
            if (from > to) throw new StoreException(416, "BAD_RANGE", "Geçersiz aralık.");
            partial = true;
        }
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Accept-Ranges", "bytes");
        ex.getResponseHeaders().set("Cache-Control", "public, max-age=86400");
        if (partial) ex.getResponseHeaders().set("Content-Range", "bytes " + from + "-" + to + "/" + len);
        long n = to - from + 1;
        ex.sendResponseHeaders(partial ? 206 : 200, n);
        try (RandomAccessFile in = new RandomAccessFile(f, "r"); OutputStream os = ex.getResponseBody()) {
            in.seek(from);
            byte[] buf = new byte[65536];
            while (n > 0) {
                int r = in.read(buf, 0, (int) Math.min(buf.length, n));
                if (r < 0) break;
                os.write(buf, 0, r);
                n -= r;
            }
        }
    }

    // ------------------------------------------------------------ iki asamali dogrulama

    static String normalize(String s) {
        return s.replace('İ', 'i').replace('I', 'i').replace('ı', 'i').toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    private static String hash(String salt, String answer) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] h = (salt + normalize(answer)).getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 20000; i++) {
            md.update(salt.getBytes(StandardCharsets.UTF_8));
            h = md.digest(h);
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : h) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private JsonObject twofa(UUID uuid) {
        synchronized (data) {
            JsonObject all = data.obj("twofa");
            return all.has(uuid.toString()) ? all.getAsJsonObject(uuid.toString()).deepCopy() : null;
        }
    }

    private void twofaStatus(HttpExchange ex, ApiServer.Session s) throws Exception {
        JsonObject o = new JsonObject();
        JsonObject t = twofa(s.uuid());
        o.addProperty("enabled", t != null);
        if (t != null) o.addProperty("question", t.get("question").getAsString());
        JsonArray q = new JsonArray();
        for (String x : QUESTIONS) q.add(x);
        o.add("questions", q);
        api.sendJson(ex, 200, o);
    }

    private void twofaSave(HttpExchange ex, ApiServer.Session s) throws Exception {
        JsonObject b = api.body(ex);
        api.checkPasswordLimited(ex, s, api.str(b, "password"));
        boolean disable = b.has("disable") && b.get("disable").getAsBoolean();
        JsonObject t = null;
        if (!disable) {
            String q = text(b, "question", 100), a = text(b, "answer", 60);
            if (q.length() < 5) throw new StoreException(400, "BAD_QUESTION", "Bir soru seç.");
            if (normalize(a).length() < 2) throw new StoreException(400, "BAD_ANSWER", "Cevap en az 2 karakter olmalı.");
            String salt = hex(16);
            t = new JsonObject();
            t.addProperty("question", q);
            t.addProperty("salt", salt);
            t.addProperty("hash", hash(salt, a));
        }
        synchronized (data) {
            if (t == null) data.obj("twofa").remove(s.uuid().toString());
            else data.obj("twofa").add(s.uuid().toString(), t);
            data.save();
        }
        ok(ex);
    }

    /** Sifre dogru ama 2FA aciksa: token yerine bilet + soru doner. */
    JsonObject challenge(ApiServer.Session session) {
        JsonObject t = twofa(session.uuid());
        if (t == null) return null;
        long now = System.currentTimeMillis();
        tickets.values().removeIf(x -> x.expires < now);
        Ticket k = new Ticket();
        k.session = session;
        k.expires = now + 5 * 60_000;
        String id = hex(24);
        tickets.put(id, k);
        JsonObject o = new JsonObject();
        o.addProperty("needs2fa", true);
        o.addProperty("ticket", id);
        o.addProperty("question", t.get("question").getAsString());
        return o;
    }

    private void twofaLogin(HttpExchange ex) throws Exception {
        JsonObject b = api.body(ex);
        String id = api.str(b, "ticket");
        Ticket k = tickets.get(id);
        if (k == null || k.expires < System.currentTimeMillis()) {
            throw new StoreException(410, "TICKET_EXPIRED", "Süre doldu, tekrar giriş yap.");
        }
        api.checkLocked(ex, k.session.name());
        JsonObject t = twofa(k.session.uuid());
        synchronized (k) {
            if (t != null && !MessageDigest.isEqual(
                    hash(t.get("salt").getAsString(), api.str(b, "answer")).getBytes(StandardCharsets.UTF_8),
                    t.get("hash").getAsString().getBytes(StandardCharsets.UTF_8))) {
                api.failed(ex, k.session.name());
                if (++k.tries >= 5) tickets.remove(id);
                throw new StoreException(401, "WRONG_ANSWER", "Cevap yanlış.");
            }
            if (tickets.remove(id) == null) throw new StoreException(410, "TICKET_EXPIRED", "Tekrar giriş yap.");
        }
        api.finishLogin(ex, k.session);
    }

    // ------------------------------------------------------------ hediye / siparis

    private void players(HttpExchange ex, ApiServer.Session s) throws Exception {
        String q = api.queryParam(ex, "q", "").toLowerCase(Locale.ROOT);
        List<String> names = plugin.accounts().allNames();
        names.sort(String.CASE_INSENSITIVE_ORDER);
        JsonArray a = new JsonArray();
        for (String n : names) {
            if (a.size() >= 60) break;
            if (n.equalsIgnoreCase(s.name()) || !n.toLowerCase(Locale.ROOT).contains(q)) continue;
            a.add(n);
        }
        JsonObject o = new JsonObject();
        o.add("players", a);
        api.sendJson(ex, 200, o);
    }

    private void clearOrders(HttpExchange ex) throws Exception {
        JsonObject b = api.body(ex);
        String what = api.str(b, "what");
        Set<String> st = new LinkedHashSet<>();
        if (what.equals("approved") || what.equals("all")) st.add(Order.DELIVERED);
        if (what.equals("rejected") || what.equals("all")) {
            st.add(Order.REJECTED);
            st.add(Order.FAILED);
        }
        if (st.isEmpty()) throw new StoreException(400, "BAD_REQUEST", "Neyin temizleneceğini seç.");
        JsonObject o = new JsonObject();
        o.addProperty("removed", store.orders().purge(st));
        api.sendJson(ex, 200, o);
    }

    // ------------------------------------------------------------ gunluk giris

    private YamlConfiguration dailyConfig() {
        File f = new File(plugin.getDataFolder(), "daily.yml");
        if (!f.exists()) plugin.saveResource("daily.yml", false);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        // Eski varsayilan: 4. gun Noel Baba Sapkasi (BattlePass odulu) -> bir kez degistir
        if ("xmas_hat".equals(y.getString("rewards.4.oraxen"))) {
            y.set("rewards.4", null);
            y.set("rewards.4.name", "2 Ölümsüzlük Totemi");
            y.set("rewards.4.icon", "totem");
            y.set("rewards.4.commands", List.of("minecraft:give %player% totem_of_undying 1", "minecraft:give %player% totem_of_undying 1"));
            try {
                y.save(f);
            } catch (java.io.IOException e) {
                plugin.getLogger().warning("daily.yml guncellenemedi: " + e.getMessage());
            }
        }
        // 3.2: etkinlik 10 Ocak'ta biter (dosyada "end" yoksa bir kez eklenir)
        if (!y.contains("end")) {
            y.set("end", "2027-01-10");
            try {
                y.save(f);
            } catch (java.io.IOException e) {
                plugin.getLogger().warning("daily.yml guncellenemedi: " + e.getMessage());
            }
        }
        return y;
    }

    /** Son gun (dahil). Bos ya da hatali ise sinir yok. */
    private static LocalDate dailyEnd(YamlConfiguration y) {
        Object v = y.get("end");
        if (v instanceof java.util.Date d) return d.toInstant().atZone(ZoneId.of("UTC")).toLocalDate();
        try {
            return LocalDate.parse(String.valueOf(v));
        } catch (Exception e) {
            return null;
        }
    }

    private LocalDate dailyStart(YamlConfiguration y) {
        String s = y.getString("start", "");
        synchronized (data) {
            if (s == null || s.isBlank()) s = data.str("dailyStart", "");
            try {
                return LocalDate.parse(s);
            } catch (Exception e) {
                LocalDate t = LocalDate.now(ZONE);
                data.put("dailyStart", t.toString());
                data.save();
                return t;
            }
        }
    }

    private JsonObject daily(UUID uuid) {
        YamlConfiguration y = dailyConfig();
        LocalDate today = LocalDate.now(ZONE), start = dailyStart(y);
        long since = ChronoUnit.DAYS.between(start, today);
        boolean open = y.getBoolean("enabled", true) && since >= 0 && since < y.getInt("days", 30);
        LocalDate end = dailyEnd(y);
        if (end != null && today.isAfter(end)) open = false;
        int count = 0;
        String last = "";
        synchronized (data) {
            JsonObject all = data.obj("daily");
            if (all.has(uuid.toString())) {
                JsonObject p = all.getAsJsonObject(uuid.toString());
                if (p.has("start") && p.get("start").getAsString().equals(start.toString())) {
                    count = p.get("count").getAsInt();
                    last = p.get("last").getAsString();
                }
            }
        }
        JsonObject o = new JsonObject();
        o.addProperty("open", open);
        if (end != null) o.addProperty("end", end.toString());
        o.addProperty("title", y.getString("title", "Günlük Giriş"));
        o.addProperty("count", count);
        o.addProperty("canClaim", open && count < 7 && !last.equals(today.toString()));
        o.addProperty("claimedToday", last.equals(today.toString()));
        JsonArray rw = new JsonArray();
        for (int i = 1; i <= 7; i++) {
            JsonObject r = new JsonObject();
            r.addProperty("name", y.getString("rewards." + i + ".name", "Ödül " + i));
            r.addProperty("icon", y.getString("rewards." + i + ".icon", "gift"));
            r.addProperty("oraxen", y.getString("rewards." + i + ".oraxen", ""));
            rw.add(r);
        }
        o.add("rewards", rw);
        return o;
    }

    private void dailyClaim(HttpExchange ex, ApiServer.Session s) throws Exception {
        synchronized (claimLock) {
            JsonObject st = daily(s.uuid());
            if (!st.get("canClaim").getAsBoolean()) {
                throw new StoreException(409, "NOT_AVAILABLE", "Bugünün ödülünü zaten aldın ya da etkinlik kapalı.");
            }
            int day = st.get("count").getAsInt() + 1;
            YamlConfiguration y = dailyConfig();
            List<String> cmds = y.getStringList("rewards." + day + ".commands");
            if (cmds.isEmpty()) throw new StoreException(500, "NO_REWARD", "Bu günün ödülü ayarlanmamış.");
            String name = y.getString("rewards." + day + ".name", "Ödül " + day);
            synchronized (data) {
                JsonObject p = new JsonObject();
                p.addProperty("start", dailyStart(y).toString());
                p.addProperty("count", day);
                p.addProperty("last", LocalDate.now(ZONE).toString());
                data.obj("daily").add(s.uuid().toString(), p);
                data.save();
            }
            store.reward(s.uuid(), s.name(), "daily", day + ". gün: " + name, cmds);
        }
        api.sendJson(ex, 200, daily(s.uuid()));
    }

    // ------------------------------------------------------------ battlepass

    private String claimMode() {
        String m = plugin.getConfig().getString("store.battlepass.app-claim", "on").toLowerCase(Locale.ROOT);
        // Uygulama "offline" degerini "uygulamadan alinabilir" olarak okur
        return m.equals("off") || m.equals("false") ? "off" : "offline";
    }

    private BattlePassLive live() {
        org.bukkit.plugin.Plugin bp = plugin.getServer().getPluginManager().getPlugin("BattlePass");
        return bp != null && bp.isEnabled() ? new BattlePassLive(bp) : null;
    }

    /** Bukkit / BattlePass islemlerini ana is parcaciginda calistirip sonucunu bekler (Paper ve Folia). */
    private <T> T onMain(java.util.concurrent.Callable<T> job) throws Exception {
        java.util.concurrent.CompletableFuture<T> f = new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.atomic.AtomicBoolean taken = new java.util.concurrent.atomic.AtomicBoolean();
        plugin.getServer().getGlobalRegionScheduler().execute(plugin, () -> {
            if (!taken.compareAndSet(false, true)) return; // istek zaman asimina ugradi, sonradan calistirma
            try {
                f.complete(job.call());
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        try {
            try {
                return f.get(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.TimeoutException e) {
                if (taken.compareAndSet(false, true)) throw e;
                return f.get();
            }
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof Exception x) throw x;
            throw e;
        }
    }

    private Set<String> appClaims(UUID uuid, String season) {
        Set<String> out = new LinkedHashSet<>();
        synchronized (data) {
            JsonObject all = data.obj("bpClaims");
            String key = uuid + "@" + season;
            if (all.has(key)) for (JsonElement e : all.getAsJsonArray(key)) out.add(e.getAsString());
        }
        return out;
    }

    private JsonObject bpJson(UUID uuid) throws Exception {
        if (!battlePass.available()) throw new StoreException(404, "NO_BATTLEPASS", "BattlePass eklentisi bulunamadı.");
        JsonObject o = battlePass.json(uuid);
        String season = o.has("seasonEnd") ? o.get("seasonEnd").getAsString() : "";
        Set<String> mine = appClaims(uuid, season);
        for (JsonElement el : o.getAsJsonArray("levels")) {
            JsonObject l = el.getAsJsonObject();
            int lv = l.get("level").getAsInt();
            if (mine.contains("f" + lv)) l.addProperty("freeClaimed", true);
            if (mine.contains("p" + lv)) l.addProperty("premiumClaimed", true);
        }
        // Eklenti bellegindeki veri veritabanindan daha gunceldir
        boolean blocked = onMain(() -> {
            BattlePassLive live = live();
            Object d = live == null ? null : live.data(uuid);
            if (d != null) {
                int per = o.get("xpPerLevel").getAsInt();
                o.addProperty("level", Math.max(1, live.level(d)));
                o.addProperty("xp", live.xp(d) % per);
                o.addProperty("premium", live.premium(d));
                for (JsonElement el : o.getAsJsonArray("levels")) {
                    JsonObject l = el.getAsJsonObject();
                    int lv = l.get("level").getAsInt();
                    if (live.claimed(d, false).contains(lv)) l.addProperty("freeClaimed", true);
                    if (live.claimed(d, true).contains(lv)) l.addProperty("premiumClaimed", true);
                }
            }
            return Bukkit.getPlayer(uuid) != null && live == null;
        });
        // "online": uygulamadan alma, oyuncu oyunda oldugu icin engelli mi
        o.addProperty("online", blocked);
        o.addProperty("claimMode", claimMode());
        return o;
    }

    private void battlepass(HttpExchange ex, ApiServer.Session s) throws Exception {
        api.sendJson(ex, 200, bpJson(s.uuid()));
    }

    private void battlepassClaim(HttpExchange ex, ApiServer.Session s) throws Exception {
        JsonObject b = api.body(ex);
        int level = b.has("level") ? b.get("level").getAsInt() : 0;
        boolean premium = b.has("premium") && b.get("premium").getAsBoolean();
        if (!claimMode().equals("offline")) {
            throw new StoreException(403, "CLAIM_OFF", "Ödüller oyun içinden /battlepass ile alınıyor.");
        }
        synchronized (claimLock) {
            if (!battlePass.available()) throw new StoreException(404, "NO_BATTLEPASS", "BattlePass eklentisi bulunamadı.");
            if (level < 1) throw new StoreException(409, "LOCKED", "Bu seviyeye henüz ulaşmadın.");
            JsonObject cur = battlePass.json(s.uuid());
            String season = cur.has("seasonEnd") ? cur.get("seasonEnd").getAsString() : "";
            BattlePass.State st = battlePass.state(s.uuid());
            // Kontrol + verme tek seferde ana is parcaciginda: arada oyuncu girip cikamaz
            onMain(() -> {
                claimNow(s, level, premium, season, st);
                return null;
            });
        }
        api.sendJson(ex, 200, bpJson(s.uuid()));
    }

    private void claimNow(ApiServer.Session s, int level, boolean premium, String season, BattlePass.State st)
            throws Exception {
        String key = (premium ? "p" : "f") + level;
        BattlePassLive live = live();
        Object d = live == null ? null : live.data(s.uuid());
        org.bukkit.entity.Player player = Bukkit.getPlayer(s.uuid());
        if (player != null && live == null) {
            throw new StoreException(409, "ONLINE", "Şu an oyundasın: /battlepass ile al.");
        }
        if (player != null && d == null) {
            throw new StoreException(409, "LOADING", "BattlePass verin yükleniyor, birkaç saniye sonra tekrar dene.");
        }
        int reached = d != null ? live.level(d) : (st.exists ? st.level : 0);
        boolean hasPremium = d != null ? live.premium(d) : st.premium;
        if (level > reached) throw new StoreException(409, "LOCKED", "Bu seviyeye henüz ulaşmadın.");
        if (premium && !hasPremium) throw new StoreException(403, "NO_PREMIUM", "Premium BattlePass gerekli.");
        boolean taken = d != null ? live.claimed(d, premium).contains(level) : (premium ? st.prem : st.free).contains(level);
        if (taken || appClaims(s.uuid(), season).contains(key)) {
            throw new StoreException(409, "CLAIMED", "Bu ödül zaten alınmış.");
        }
        List<BattlePass.Reward> rewards = battlePass.rewards(premium, level);
        if (rewards.isEmpty()) throw new StoreException(404, "NO_REWARD", "Bu seviyede ödül yok.");

        if (player != null) {
            // Oyunda: eklenti kendi /battlepass koduyla verir
            if (!live.claim(player, d, level, premium)) {
                throw new StoreException(500, "CLAIM_FAILED", "Ödül verilemedi, /battlepass ile dene.");
            }
            return;
        }
        List<String> cmds = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (BattlePass.Reward r : rewards) {
            names.add(r.name);
            if (!r.command.isBlank()) cmds.add(r.command.replace("<player>", "%player%"));
            else if (!r.serialized.isBlank()) cmds.add("serialized:" + r.serialized);
            else if (!r.material.isBlank()) {
                cmds.add("minecraft:give %player% " + r.material.toLowerCase(Locale.ROOT) + " " + r.amount);
            }
        }
        synchronized (data) {
            JsonObject all = data.obj("bpClaims");
            String k = s.uuid() + "@" + season;
            if (!all.has(k)) all.add(k, new JsonArray());
            all.getAsJsonArray(k).add(key);
            data.save();
        }
        // Veri hala bellekteyse orayi guncelle (yoksa eklenti eski veriyi geri yazar)
        if (d != null) live.mark(s.uuid(), d, level, premium);
        else battlePass.markClaimed(s.uuid(), premium, level);
        store.reward(s.uuid(), s.name(), "battlepass",
                "Battlepass " + level + ". seviye: " + String.join(", ", names), cmds);
    }

    // ------------------------------------------------------------ koleksiyon

    private YamlConfiguration collectionsConfig() {
        File f = new File(plugin.getDataFolder(), "collections.yml");
        if (!f.exists()) plugin.saveResource("collections.yml", false);
        return YamlConfiguration.loadConfiguration(f);
    }

    /** Oyuncunun envanteri + ender sandigindaki Oraxen esyalari. Cevrimdisiysa son tarama. */
    private Set<String> owned(UUID uuid) {
        Player p = Bukkit.getPlayer(uuid);
        Set<String> found = new LinkedHashSet<>();
        if (p != null) {
            CompletableFuture<Set<String>> f = new CompletableFuture<>();
            p.getScheduler().run(plugin, task -> {
                Set<String> ids = new LinkedHashSet<>();
                scan(p.getInventory().getContents(), ids);
                scan(p.getEnderChest().getContents(), ids);
                f.complete(ids);
            }, () -> f.complete(null));
            try {
                Set<String> ids = f.get(3, TimeUnit.SECONDS);
                if (ids != null) {
                    JsonArray a = new JsonArray();
                    ids.forEach(a::add);
                    synchronized (data) {
                        data.obj("owned").add(uuid.toString(), a);
                        data.save();
                    }
                    return ids;
                }
            } catch (Exception e) {
                plugin.getLogger().warning("Envanter taranamadi: " + e.getMessage());
            }
        }
        synchronized (data) {
            JsonObject all = data.obj("owned");
            if (all.has(uuid.toString())) for (JsonElement e : all.getAsJsonArray(uuid.toString())) found.add(e.getAsString());
        }
        return found;
    }

    private static void scan(ItemStack[] contents, Set<String> out) {
        NamespacedKey key = new NamespacedKey("oraxen", "id");
        for (ItemStack it : contents) {
            if (it == null || !it.hasItemMeta()) continue;
            String id = it.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING);
            if (id != null) out.add(id);
        }
    }

    /** owners.yml: oyunda envanter taramasindan bagimsiz olarak "sahip" gosterilecek setler/esyalar. */
    private List<String> grants(String name) {
        File f = new File(plugin.getDataFolder(), "owners.yml");
        if (!f.exists()) plugin.saveResource("owners.yml", false);
        ConfigurationSection p = YamlConfiguration.loadConfiguration(f).getConfigurationSection("players");
        List<String> out = new ArrayList<>();
        if (p != null) for (String k : p.getKeys(false)) if (k.equalsIgnoreCase(name)) out.addAll(p.getStringList(k));
        return out;
    }

    private static boolean granted(List<String> grants, String set, String id) {
        return grants.contains("*") || grants.contains("set:" + set) || grants.contains(id);
    }

    private JsonObject collection(ApiServer.Session s, boolean admin) {
        Set<String> own = owned(s.uuid());
        List<String> grants = grants(s.name());
        Set<String> hidden = new LinkedHashSet<>();
        synchronized (data) {
            for (JsonElement e : data.arr("hidden")) hidden.add(e.getAsString());
        }
        Map<String, OraxenCatalog.Item> all = oraxen.items();
        YamlConfiguration y = collectionsConfig();
        JsonArray cats = new JsonArray();
        ConfigurationSection cs = y.getConfigurationSection("categories");
        if (cs != null) {
            for (String ck : cs.getKeys(false)) {
                ConfigurationSection c = cs.getConfigurationSection(ck);
                if (c == null) continue;
                JsonObject co = new JsonObject();
                co.addProperty("key", ck);
                co.addProperty("name", c.getString("name", ck));
                JsonArray sets = new JsonArray();
                ConfigurationSection ss = c.getConfigurationSection("sets");
                if (ss != null) {
                    for (String sk : ss.getKeys(false)) {
                        boolean setHidden = hidden.contains("set:" + sk);
                        if (setHidden && !admin) continue;
                        Set<String> ids = new LinkedHashSet<>();
                        for (String file : ss.getStringList(sk + ".files")) ids.addAll(oraxen.idsOfFile(file));
                        ids.addAll(ss.getStringList(sk + ".items"));
                        JsonArray items = new JsonArray();
                        for (String id : ids) {
                            OraxenCatalog.Item it = all.get(id);
                            boolean h = hidden.contains("item:" + id);
                            if (it == null || (h && !admin)) continue;
                            JsonObject io = new JsonObject();
                            io.addProperty("id", id);
                            io.addProperty("name", it.name);
                            io.addProperty("slot", it.slot);
                            io.addProperty("owned", own.contains(id) || granted(grants, sk, id));
                            if (h) io.addProperty("hidden", true);
                            items.add(io);
                        }
                        if (items.size() == 0 && !admin) continue;
                        JsonObject so = new JsonObject();
                        so.addProperty("key", sk);
                        so.addProperty("name", ss.getString(sk + ".name", sk));
                        if (setHidden) so.addProperty("hidden", true);
                        JsonArray link = new JsonArray();
                        for (String l : ss.getStringList(sk + ".link")) link.add(l);
                        so.add("link", link);
                        so.add("items", items);
                        sets.add(so);
                    }
                }
                co.add("sets", sets);
                cats.add(co);
            }
        }
        JsonObject out = new JsonObject();
        out.add("categories", cats);
        out.addProperty("version", oraxen.version());
        return out;
    }

    private void hide(HttpExchange ex) throws Exception {
        JsonObject b = api.body(ex);
        String key = api.str(b, "key");
        if (!key.matches("(set|item):[a-z0-9_\\-]{1,64}")) throw new StoreException(400, "BAD_REQUEST", "Geçersiz istek.");
        boolean h = b.has("hidden") && b.get("hidden").getAsBoolean();
        synchronized (data) {
            JsonArray next = new JsonArray();
            for (JsonElement e : data.arr("hidden")) if (!e.getAsString().equals(key)) next.add(e.getAsString());
            if (h) next.add(key);
            data.set("hidden", next);
            data.save();
        }
        ok(ex);
    }
}
