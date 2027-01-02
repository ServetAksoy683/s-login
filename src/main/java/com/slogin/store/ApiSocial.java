package com.slogin.store;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.slogin.SLogin;
import com.sun.net.httpserver.HttpExchange;

import java.io.File;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 3.2: profil, avatar ve cerceve magazasi, takip, sohbet, urun yorumlari ve satis sayilari (social.json). */
class ApiSocial {

    private static final class Cos {
        final String kind, id, name;
        final double price;

        Cos(String kind, String id, String name, double price) {
            this.kind = kind;
            this.id = id;
            this.name = name;
            this.price = price;
        }
    }

    private static final Map<String, Cos> CATALOG = new LinkedHashMap<>();

    private static void add(String kind, String id, String name, double price) {
        CATALOG.put(id, new Cos(kind, id, name, price));
    }

    static {
        add("avatar", "skin", "Kendi skinim", 0);
        add("avatar", "v_gezgin", "Gezgin", 0);
        add("avatar", "v_madenci", "Madenci", 0);
        add("avatar", "v_okcu", "Okçu", 0);
        add("avatar", "v_ciftci", "Çiftçi", 0);
        add("avatar", "v_kurbaga", "Kurbağa", 400);
        add("avatar", "v_kedi", "Kedi", 500);
        add("avatar", "v_tilki", "Tilki", 500);
        add("avatar", "v_sovalye", "Şövalye", 500);
        add("avatar", "v_korsan", "Korsan", 600);
        add("avatar", "v_panda", "Panda", 600);
        add("avatar", "v_elf", "Noel Elfi", 700);
        add("avatar", "v_kardan", "Kardan Adam", 700);
        add("avatar", "v_buyucu", "Büyücü", 750);
        add("avatar", "v_ninja", "Ninja", 750);
        add("avatar", "v_robot", "Robot", 800);
        add("avatar", "v_astronot", "Astronot", 900);
        add("avatar", "v_ejder", "Ejderha", 1500);
        add("avatar", "v_kral", "Kral", 2000);
        add("frame", "none", "Çerçevesiz", 0);
        add("frame", "f_beyaz", "Beyaz", 0);
        add("frame", "f_siyah", "Siyah", 0);
        add("frame", "f_kirmizi", "Kırmızı", 250);
        add("frame", "f_mavi", "Mavi", 250);
        add("frame", "f_yesil", "Yeşil", 250);
        add("frame", "f_mor", "Mor", 250);
        add("frame", "f_turuncu", "Turuncu", 250);
        add("frame", "f_pembe", "Pembe", 250);
        add("frame", "f_altin", "Altın", 500);
        add("frame", "f_elmas", "Elmas", 500);
        add("frame", "f_netherite", "Netherite", 600);
        add("frame", "a_noel", "Noel", 1000);
        add("frame", "a_okyanus", "Okyanus", 1000);
        add("frame", "a_gunbatimi", "Gün Batımı", 1000);
        add("frame", "a_zehir", "Zehir", 1000);
        add("frame", "a_zumrut", "Zümrüt Nabzı", 1200);
        add("frame", "a_neon", "Neon", 1200);
        add("frame", "a_ates", "Ateş", 1500);
        add("frame", "a_buz", "Buz", 1500);
        add("frame", "a_lav", "Lav", 1500);
        add("frame", "a_portal", "Portal", 1500);
        add("frame", "a_altin", "Altın Parıltı", 1800);
        add("frame", "a_simsek", "Şimşek", 1800);
        add("frame", "a_elmas", "Elmas Işıltısı", 2000);
        add("frame", "a_gokkusagi", "Gökkuşağı", 2000);
        add("frame", "a_galaksi", "Galaksi", 2500);
        add("frame", "a_rgb", "RGB", 2500);
    }

    private final SLogin plugin;
    private final StoreService store;
    private final ApiServer api;
    private final AppData db;
    private final SecureRandom random = new SecureRandom();
    private final Object buyLock = new Object();
    private final Map<UUID, Deque<Long>> rate = new ConcurrentHashMap<>();

    ApiSocial(SLogin plugin, StoreService store, ApiServer api) {
        this.plugin = plugin;
        this.store = store;
        this.api = api;
        this.db = new AppData(plugin, "social.json");
        db.load();
        seedSales();
        seedStats();
        store.onPaid(this::recordSale);
    }

    // ------------------------------------------------------------ satis sayilari

    /** Ilk acilista eski siparisler sayilir; sonrasinda siparis temizlense de sayac korunur. */
    private void seedSales() {
        synchronized (db) {
            if ("yes".equals(db.str("seeded", ""))) return;
            for (String status : new String[]{Order.PAID, Order.DELIVERED}) {
                for (Order o : store.orders().withStatus(status, Integer.MAX_VALUE)) count(o);
            }
            db.put("seeded", "yes");
            db.save();
        }
    }

    /** Profil istatistikleri: siparis sayisi, harcanan TL, alinan etkinlik odulu. */
    private JsonObject stats(UUID uuid) {
        JsonObject o = new JsonObject();
        synchronized (db) {
            JsonObject all = db.obj("stats"), st = all.has(uuid.toString()) ? all.getAsJsonObject(uuid.toString()) : new JsonObject();
            o.addProperty("orders", st.has("orders") ? st.get("orders").getAsInt() : 0);
            o.addProperty("spent", st.has("tl") ? Math.round(st.get("tl").getAsDouble() * 100) / 100.0 : 0);
        }
        int events = 0;
        AppData app = store.data();
        synchronized (app) {
            JsonObject daily = app.obj("daily");
            if (daily.has(uuid.toString())) events += daily.getAsJsonObject(uuid.toString()).get("count").getAsInt();
            for (Map.Entry<String, JsonElement> e : app.obj("bpClaims").entrySet()) {
                if (e.getKey().startsWith(uuid + "@")) events += e.getValue().getAsJsonArray().size();
            }
        }
        o.addProperty("events", events);
        return o;
    }

    private void tally(Order o) {
        JsonObject st = child(db.obj("stats"), o.uuid.toString());
        st.addProperty("orders", (st.has("orders") ? st.get("orders").getAsInt() : 0) + 1);
        if (!"coin".equals(o.currency) && !"balance".equals(o.method)) {
            st.addProperty("tl", (st.has("tl") ? st.get("tl").getAsDouble() : 0) + o.total);
        }
    }

    private void count(Order o) {
        for (Order.Line l : o.lines) {
            JsonObject sold = db.obj("sold");
            sold.addProperty(l.productId, (sold.has(l.productId) ? sold.get(l.productId).getAsInt() : 0) + l.qty);
            child(db.obj("bought"), o.uuid.toString()).addProperty(l.productId, true);
        }
    }

    private void seedStats() {
        synchronized (db) {
            if ("yes".equals(db.str("seededStats", ""))) return;
            for (String status : new String[]{Order.PAID, Order.DELIVERED}) {
                for (Order o : store.orders().withStatus(status, Integer.MAX_VALUE)) {
                    // odul teslimatlari alisveris sayilmaz
                    if (o.total > 0) tally(o);
                }
            }
            db.put("seededStats", "yes");
            db.save();
        }
    }

    private void recordSale(Order o) {
        synchronized (db) {
            count(o);
            tally(o);
            db.save();
        }
    }

    void decorate(JsonObject product, String id) {
        synchronized (db) {
            JsonObject sold = db.obj("sold"), all = db.obj("reviews");
            product.addProperty("sold", sold.has(id) ? sold.get(id).getAsInt() : 0);
            int n = 0, sum = 0;
            if (all.has(id)) {
                for (Map.Entry<String, JsonElement> e : all.getAsJsonObject(id).entrySet()) {
                    sum += e.getValue().getAsJsonObject().get("stars").getAsInt();
                    n++;
                }
            }
            product.addProperty("ratings", n);
            product.addProperty("rating", n == 0 ? 0 : Math.round(sum * 10.0 / n) / 10.0);
        }
    }

    // ------------------------------------------------------------ yardimcilar

    private static JsonObject child(JsonObject parent, String key) {
        if (!parent.has(key)) parent.add(key, new JsonObject());
        return parent.getAsJsonObject(key);
    }

    private static String get(JsonObject o, String key, String def) {
        return o.has(key) ? o.get(key).getAsString() : def;
    }

    private JsonObject profile(UUID uuid) {
        return child(db.obj("profiles"), uuid.toString());
    }

    private JsonObject custom(String id) {
        for (JsonElement e : db.arr("avatars")) {
            if (e.getAsJsonObject().get("id").getAsString().equals(id)) return e.getAsJsonObject();
        }
        return null;
    }

    /** Baskalarina gosterilen kisa kimlik: ad, avatar, cerceve. Kaldirilan gorunum varsayilana doner. */
    private JsonObject user(UUID uuid) {
        JsonObject p = profile(uuid), o = new JsonObject();
        String name = plugin.accounts().getName(uuid);
        o.addProperty("name", name == null ? get(p, "name", "?") : name);
        String av = get(p, "avatar", "skin"), frame = get(p, "frame", "none");
        JsonObject ca = av.startsWith("u_") ? custom(av) : null;
        if (av.startsWith("u_") ? ca == null || !kindOf(ca).equals("avatar") : hidden(av)) av = "skin";
        JsonObject cf = frame.startsWith("u_") ? custom(frame) : null;
        if (frame.startsWith("u_") ? cf == null || !kindOf(cf).equals("frame") : hidden(frame)) {
            frame = "none";
            cf = null;
        }
        o.addProperty("avatar", av);
        if (ca != null && !av.equals("skin")) o.addProperty("img", ca.get("image").getAsString());
        o.addProperty("frame", frame);
        if (cf != null) {
            o.addProperty("fimg", cf.get("image").getAsString());
            o.addProperty("fmode", get(cf, "mode", "over"));
        }
        return o;
    }

    private static String kindOf(JsonObject custom) {
        return get(custom, "kind", "avatar");
    }

    private boolean hidden(String id) {
        return db.obj("hidden").has(id);
    }

    private UUID byName(String name) throws StoreException {
        UUID u = name.matches("[A-Za-z0-9_.]{1,32}") ? plugin.accounts().findUuidByName(name) : null;
        if (u == null) throw new StoreException(404, "NO_PLAYER", "Oyuncu bulunamadı.");
        return u;
    }

    private boolean follows(UUID a, UUID b) {
        JsonObject all = db.obj("follows");
        return all.has(a.toString()) && all.getAsJsonObject(a.toString()).has(b.toString());
    }

    private List<UUID> following(UUID a) {
        List<UUID> out = new ArrayList<>();
        JsonObject all = db.obj("follows");
        if (all.has(a.toString())) {
            for (String k : all.getAsJsonObject(a.toString()).keySet()) out.add(UUID.fromString(k));
        }
        return out;
    }

    private List<UUID> followers(UUID a) {
        List<UUID> out = new ArrayList<>();
        for (Map.Entry<String, JsonElement> e : db.obj("follows").entrySet()) {
            if (e.getValue().getAsJsonObject().has(a.toString())) out.add(UUID.fromString(e.getKey()));
        }
        return out;
    }

    private static String pair(UUID a, UUID b) {
        String x = a.toString(), y = b.toString();
        return x.compareTo(y) < 0 ? x + "|" + y : y + "|" + x;
    }

    private JsonArray thread(UUID a, UUID b) {
        JsonObject dms = db.obj("dms");
        String k = pair(a, b);
        if (!dms.has(k)) dms.add(k, new JsonArray());
        return dms.getAsJsonArray(k);
    }

    private long readAt(UUID me, UUID peer) {
        JsonObject all = db.obj("reads");
        if (!all.has(me.toString())) return 0;
        JsonObject r = all.getAsJsonObject(me.toString());
        return r.has(peer.toString()) ? r.get(peer.toString()).getAsLong() : 0;
    }

    private int unread(UUID me, UUID peer) {
        JsonObject dms = db.obj("dms");
        String k = pair(me, peer);
        if (!dms.has(k)) return 0;
        long since = readAt(me, peer);
        int n = 0;
        for (JsonElement e : dms.getAsJsonArray(k)) {
            JsonObject m = e.getAsJsonObject();
            if (m.get("at").getAsLong() > since && !m.get("f").getAsString().equals(me.toString())) n++;
        }
        return n;
    }

    private void limit(UUID uuid) throws StoreException {
        long now = System.currentTimeMillis();
        Deque<Long> q = rate.computeIfAbsent(uuid, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > 30_000) q.pollFirst();
            if (q.size() >= 20) throw new StoreException(429, "RATE", "Çok hızlısın, biraz bekle.");
            q.addLast(now);
        }
    }

    private String clean(String s, int max) throws StoreException {
        s = s.replaceAll("[\\p{Cntrl}&&[^\n]]|[\\u202A-\\u202E\\u2066-\\u2069]", "").replaceAll("\n{3,}", "\n\n").strip();
        if (s.length() > max) throw new StoreException(400, "TOO_LONG", "Metin çok uzun (en fazla " + max + ").");
        return s;
    }

    /** Uygulamadan verilen fiyat > config.yml > varsayilan. Cagiran db kilidini tutar. */
    private double priceOf(Cos c) {
        if (c.id.equals("skin") || c.id.equals("none")) return 0;
        JsonObject set = db.obj("prices");
        if (set.has(c.id)) return set.get(c.id).getAsDouble();
        return Math.max(0, plugin.getConfig().getDouble("store.cosmetics.price." + c.id, c.price));
    }

    private boolean owns(JsonObject profile, String id) {
        return profile.has("owned") && profile.getAsJsonObject("owned").has(id);
    }

    // ------------------------------------------------------------ yonlendirme

    boolean route(HttpExchange ex, String method, String path) throws Exception {
        boolean get = method.equals("GET"), post = method.equals("POST");
        if (get && path.equals("/api/social")) {
            summary(ex, api.auth(ex));
        } else if (get && path.equals("/api/cos")) {
            catalog(ex, api.auth(ex));
        } else if (post && path.equals("/api/cos/buy")) {
            buy(ex, api.auth(ex));
        } else if (post && path.equals("/api/cos/equip")) {
            equip(ex, api.auth(ex));
        } else if (post && path.equals("/api/profile")) {
            ApiServer.Session s = api.auth(ex);
            String bio = clean(api.str(api.body(ex), "bio"), 160);
            synchronized (db) {
                profile(s.uuid()).addProperty("bio", bio);
                db.save();
            }
            ok(ex);
        } else if (get && path.startsWith("/api/user/")) {
            view(ex, api.auth(ex), path.substring("/api/user/".length()));
        } else if (post && path.equals("/api/follow")) {
            follow(ex, api.auth(ex));
        } else if (get && path.equals("/api/dm")) {
            inbox(ex, api.auth(ex));
        } else if (get && path.startsWith("/api/dm/")) {
            messages(ex, api.auth(ex), path.substring("/api/dm/".length()));
        } else if (post && path.startsWith("/api/dm/")) {
            send(ex, api.auth(ex), path.substring("/api/dm/".length()));
        } else if (get && path.startsWith("/api/reviews/")) {
            reviews(ex, api.auth(ex), path.substring("/api/reviews/".length()));
        } else if (post && path.equals("/api/reviews")) {
            review(ex, api.auth(ex));
        } else if (post && path.equals("/api/reviews/delete")) {
            deleteReview(ex, api.auth(ex));
        } else if (get && path.equals("/api/admin/cos")) {
            api.adminAuth(ex);
            adminList(ex);
        } else if (post && path.equals("/api/admin/cos")) {
            api.adminAuth(ex);
            addCustom(ex);
        } else if (post && path.equals("/api/admin/cos/update")) {
            api.adminAuth(ex);
            update(ex);
        } else if (post && path.equals("/api/admin/cos/delete")) {
            api.adminAuth(ex);
            remove(ex);
        } else {
            return false;
        }
        return true;
    }

    private void ok(HttpExchange ex) throws Exception {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        api.sendJson(ex, 200, o);
    }

    private void summary(HttpExchange ex, ApiServer.Session s) throws Exception {
        JsonObject o = new JsonObject();
        synchronized (db) {
            JsonObject p = profile(s.uuid());
            p.addProperty("name", s.name());
            o.add("me", user(s.uuid()));
            o.addProperty("bio", get(p, "bio", ""));
            o.addProperty("followers", followers(s.uuid()).size());
            o.addProperty("following", following(s.uuid()).size());
            int n = 0;
            long newest = 0;
            JsonObject dms = db.obj("dms");
            for (UUID u : following(s.uuid())) {
                if (!follows(u, s.uuid())) continue;
                n += unread(s.uuid(), u);
                String k = pair(s.uuid(), u);
                if (!dms.has(k) || dms.getAsJsonArray(k).size() == 0) continue;
                JsonArray t = dms.getAsJsonArray(k);
                JsonObject m = t.get(t.size() - 1).getAsJsonObject();
                if (m.get("at").getAsLong() <= newest) continue;
                newest = m.get("at").getAsLong();
                JsonObject last = new JsonObject();
                last.add("user", user(u));
                last.addProperty("text", m.get("t").getAsString());
                last.addProperty("at", newest);
                o.add("last", last);
            }
            o.addProperty("unread", n);
        }
        o.add("stats", stats(s.uuid()));
        api.sendJson(ex, 200, o);
    }

    private JsonObject item(String kind, String id, String name, double price) {
        JsonObject o = new JsonObject();
        o.addProperty("kind", kind);
        o.addProperty("id", id);
        o.addProperty("name", name);
        o.addProperty("price", price);
        return o;
    }

    /** Magaza listesi. admin=true ise kaldirilanlar da isaretli olarak gelir. */
    private JsonArray items(boolean admin) {
        JsonArray items = new JsonArray();
        JsonArray own = db.arr("avatars");
        // Yoneticinin ekledikleri (en yeni en ustte)
        for (int i = own.size() - 1; i >= 0; i--) {
            JsonObject a = own.get(i).getAsJsonObject();
            JsonObject o = item(kindOf(a), a.get("id").getAsString(), a.get("name").getAsString(), a.get("price").getAsDouble());
            o.addProperty("img", a.get("image").getAsString());
            o.addProperty("mode", get(a, "mode", "over"));
            o.addProperty("custom", true);
            items.add(o);
        }
        for (Cos c : CATALOG.values()) {
            if (!admin && hidden(c.id)) continue;
            JsonObject o = item(c.kind, c.id, c.name, priceOf(c));
            if (admin) o.addProperty("hidden", hidden(c.id));
            items.add(o);
        }
        return items;
    }

    private void catalog(HttpExchange ex, ApiServer.Session s) throws Exception {
        JsonObject out = new JsonObject();
        synchronized (db) {
            JsonObject p = profile(s.uuid());
            JsonArray items = items(false);
            for (JsonElement e : items) {
                JsonObject o = e.getAsJsonObject();
                o.addProperty("owned", o.get("price").getAsDouble() <= 0 || owns(p, o.get("id").getAsString()));
            }
            out.add("items", items);
            out.add("me", user(s.uuid()));
        }
        api.sendJson(ex, 200, out);
    }

    private void adminList(HttpExchange ex) throws Exception {
        JsonObject out = new JsonObject();
        synchronized (db) {
            out.add("items", items(true));
        }
        api.sendJson(ex, 200, out);
    }

    private static double price(JsonObject b) throws StoreException {
        double price;
        try {
            price = b.has("price") ? b.get("price").getAsDouble() : 0;
        } catch (RuntimeException e) {
            price = -1;
        }
        if (!Double.isFinite(price) || price < 0 || price > 1_000_000_000) {
            throw new StoreException(400, "BAD_REQUEST", "Geçerli bir fiyat yaz.");
        }
        return price;
    }

    private void addCustom(HttpExchange ex) throws Exception {
        JsonObject b = api.body(ex);
        String name = clean(api.str(b, "name"), 30), image = api.str(b, "image");
        String kind = api.str(b, "kind").equals("frame") ? "frame" : "avatar";
        double price = price(b);
        if (name.isEmpty()) throw new StoreException(400, "BAD_REQUEST", "Ad gerekli.");
        if (!ApiV3.MEDIA_NAME.matcher(image).matches() || image.endsWith(".mp4") || image.endsWith(".webm")
                || !new File(plugin.getDataFolder(), "store-media/" + image).isFile()) {
            throw new StoreException(400, "BAD_MEDIA", "Bir resim ya da GIF yükle.");
        }
        synchronized (db) {
            if (db.arr("avatars").size() >= 200) throw new StoreException(400, "LIMIT", "En fazla 200 özel görünüm.");
            JsonObject a = new JsonObject();
            byte[] r = new byte[6];
            random.nextBytes(r);
            StringBuilder id = new StringBuilder("u_");
            for (byte x : r) id.append(String.format("%02x", x));
            a.addProperty("id", id.toString());
            a.addProperty("kind", kind);
            a.addProperty("name", name);
            a.addProperty("price", price);
            a.addProperty("image", image);
            if (kind.equals("frame")) a.addProperty("mode", api.str(b, "mode").equals("back") ? "back" : "over");
            db.arr("avatars").add(a);
            db.save();
        }
        adminList(ex);
    }

    /** Fiyat, ad ya da magazada gorunurluk. */
    private void update(HttpExchange ex) throws Exception {
        JsonObject b = api.body(ex);
        String id = api.str(b, "id");
        if (id.equals("skin") || id.equals("none")) {
            throw new StoreException(400, "FIXED", "Varsayılan görünüm değiştirilemez.");
        }
        synchronized (db) {
            Cos c = CATALOG.get(id);
            JsonObject own = c == null ? custom(id) : null;
            if (c == null && own == null) throw new StoreException(404, "NO_ITEM", "Bu görünüm artık yok.");
            if (b.has("price")) {
                if (own != null) own.addProperty("price", price(b));
                else db.obj("prices").addProperty(id, price(b));
            }
            if (own != null && b.has("name")) {
                String name = clean(api.str(b, "name"), 30);
                if (!name.isEmpty()) own.addProperty("name", name);
            }
            if (c != null && b.has("hidden")) {
                if (b.get("hidden").getAsBoolean()) db.obj("hidden").addProperty(id, true);
                else db.obj("hidden").remove(id);
            }
            db.save();
        }
        adminList(ex);
    }

    /** Yoneticinin ekledigi gorunum ve dosyasi tamamen silinir. */
    private void remove(HttpExchange ex) throws Exception {
        String id = api.str(api.body(ex), "id");
        synchronized (db) {
            JsonArray keep = new JsonArray();
            String file = "";
            for (JsonElement e : db.arr("avatars")) {
                JsonObject a = e.getAsJsonObject();
                if (a.get("id").getAsString().equals(id)) file = a.get("image").getAsString();
                else keep.add(a);
            }
            if (file.isEmpty()) throw new StoreException(404, "NO_ITEM", "Bu görünüm artık yok.");
            db.set("avatars", keep);
            db.save();
            if (ApiV3.MEDIA_NAME.matcher(file).matches()) new File(plugin.getDataFolder(), "store-media/" + file).delete();
        }
        adminList(ex);
    }

    /** Fiyat; urun yoksa ya da kaldirildiysa hata. Cagiran db kilidini tutar. */
    private double[] lookup(String id, String[] kind) throws StoreException {
        Cos c = CATALOG.get(id);
        if (c != null && !hidden(id)) {
            kind[0] = c.kind;
            return new double[]{priceOf(c)};
        }
        JsonObject a = c == null ? custom(id) : null;
        if (a == null) throw new StoreException(404, "NO_ITEM", "Bu görünüm artık yok.");
        kind[0] = kindOf(a);
        return new double[]{a.get("price").getAsDouble()};
    }

    private void buy(HttpExchange ex, ApiServer.Session s) throws Exception {
        String id = api.str(api.body(ex), "id");
        synchronized (buyLock) {
            double price;
            synchronized (db) {
                price = lookup(id, new String[1])[0];
                if (price <= 0 || owns(profile(s.uuid()), id)) {
                    throw new StoreException(409, "OWNED", "Buna zaten sahipsin.");
                }
            }
            // Ana is parcacigini bekleyebilir: db kilidi disinda cagrilir
            if (!store.coins().withdraw(s.uuid(), price)) {
                throw new StoreException(402, "INSUFFICIENT_FUNDS", "Bakiyen yetersiz.");
            }
            synchronized (db) {
                child(profile(s.uuid()), "owned").addProperty(id, System.currentTimeMillis());
                db.save();
            }
            plugin.getLogger().info("Gorunum satildi: " + id + " -> " + s.name() + " (" + price + ")");
        }
        catalog(ex, s);
    }

    private void equip(HttpExchange ex, ApiServer.Session s) throws Exception {
        String id = api.str(api.body(ex), "id");
        synchronized (db) {
            String[] kind = new String[1];
            double price = lookup(id, kind)[0];
            JsonObject p = profile(s.uuid());
            if (price > 0 && !owns(p, id)) throw new StoreException(403, "NOT_OWNED", "Önce satın almalısın.");
            p.addProperty(kind[0], id);
            db.save();
        }
        catalog(ex, s);
    }

    private void addAvatar(HttpExchange ex) throws Exception {
        JsonObject b = api.body(ex);
        String name = clean(api.str(b, "name"), 30), image = api.str(b, "image");
        double price = b.has("price") ? b.get("price").getAsDouble() : 0;
        if (name.isEmpty() || !Double.isFinite(price) || price < 0 || price > 1_000_000_000) {
            throw new StoreException(400, "BAD_REQUEST", "Ad ve geçerli bir fiyat gerekli.");
        }
        if (!ApiV3.MEDIA_NAME.matcher(image).matches() || image.endsWith(".mp4") || image.endsWith(".webm")
                || !new File(plugin.getDataFolder(), "store-media/" + image).isFile()) {
            throw new StoreException(400, "BAD_MEDIA", "Avatar için bir resim yükle.");
        }
        synchronized (db) {
            if (db.arr("avatars").size() >= 200) throw new StoreException(400, "LIMIT", "En fazla 200 özel avatar.");
            JsonObject a = new JsonObject();
            byte[] r = new byte[6];
            random.nextBytes(r);
            StringBuilder id = new StringBuilder("u_");
            for (byte x : r) id.append(String.format("%02x", x));
            a.addProperty("id", id.toString());
            a.addProperty("name", name);
            a.addProperty("price", price);
            a.addProperty("image", image);
            db.arr("avatars").add(a);
            db.save();
        }
        ok(ex);
    }

    // ------------------------------------------------------------ profil / takip

    private JsonArray users(List<UUID> list) {
        JsonArray a = new JsonArray();
        for (int i = 0; i < list.size() && i < 100; i++) a.add(user(list.get(i)));
        return a;
    }

    private void view(HttpExchange ex, ApiServer.Session s, String name) throws Exception {
        UUID u = byName(name);
        JsonObject o = new JsonObject();
        synchronized (db) {
            List<UUID> in = followers(u), out = following(u);
            o.add("user", user(u));
            o.addProperty("bio", get(profile(u), "bio", ""));
            o.add("followers", users(in));
            o.add("following", users(out));
            o.addProperty("self", u.equals(s.uuid()));
            o.addProperty("iFollow", follows(s.uuid(), u));
            o.addProperty("followsMe", follows(u, s.uuid()));
        }
        api.sendJson(ex, 200, o);
    }

    private void follow(HttpExchange ex, ApiServer.Session s) throws Exception {
        JsonObject b = api.body(ex);
        UUID u = byName(api.str(b, "name"));
        boolean on = !b.has("follow") || b.get("follow").getAsBoolean();
        if (u.equals(s.uuid())) throw new StoreException(400, "SELF", "Kendini takip edemezsin.");
        limit(s.uuid());
        synchronized (db) {
            JsonObject mine = child(db.obj("follows"), s.uuid().toString());
            if (on) {
                if (mine.size() >= 500) throw new StoreException(400, "LIMIT", "En fazla 500 kişi takip edebilirsin.");
                mine.addProperty(u.toString(), System.currentTimeMillis());
            } else {
                mine.remove(u.toString());
            }
            db.save();
        }
        view(ex, s, plugin.accounts().getName(u));
    }

    // ------------------------------------------------------------ sohbet (sadece karsilikli takip)

    private void inbox(HttpExchange ex, ApiServer.Session s) throws Exception {
        List<JsonObject> rows = new ArrayList<>();
        synchronized (db) {
            for (UUID u : following(s.uuid())) {
                if (!follows(u, s.uuid())) continue;
                JsonObject row = new JsonObject();
                row.add("user", user(u));
                String k = pair(s.uuid(), u);
                JsonObject dms = db.obj("dms");
                if (dms.has(k) && dms.getAsJsonArray(k).size() > 0) {
                    JsonArray t = dms.getAsJsonArray(k);
                    JsonObject m = t.get(t.size() - 1).getAsJsonObject();
                    row.addProperty("last", m.get("t").getAsString());
                    row.addProperty("at", m.get("at").getAsLong());
                    row.addProperty("mine", m.get("f").getAsString().equals(s.uuid().toString()));
                } else {
                    row.addProperty("at", 0L);
                }
                row.addProperty("unread", unread(s.uuid(), u));
                rows.add(row);
            }
        }
        rows.sort(Comparator.comparingLong((JsonObject r) -> r.get("at").getAsLong()).reversed());
        JsonArray a = new JsonArray();
        rows.forEach(a::add);
        JsonObject out = new JsonObject();
        out.add("chats", a);
        api.sendJson(ex, 200, out);
    }

    private void messages(HttpExchange ex, ApiServer.Session s, String name) throws Exception {
        UUID u = byName(name);
        JsonObject out = new JsonObject();
        synchronized (db) {
            if (!follows(s.uuid(), u) || !follows(u, s.uuid())) {
                throw new StoreException(403, "NOT_MUTUAL", "Sohbet için birbirinizi takip etmelisiniz.");
            }
            JsonArray a = new JsonArray();
            long last = 0;
            for (JsonElement e : thread(s.uuid(), u)) {
                JsonObject m = e.getAsJsonObject(), o = new JsonObject();
                o.addProperty("mine", m.get("f").getAsString().equals(s.uuid().toString()));
                o.addProperty("text", m.get("t").getAsString());
                o.addProperty("at", m.get("at").getAsLong());
                last = m.get("at").getAsLong();
                a.add(o);
            }
            if (last > readAt(s.uuid(), u)) {
                child(db.obj("reads"), s.uuid().toString()).addProperty(u.toString(), last);
                db.save();
            }
            out.add("user", user(u));
            out.add("messages", a);
        }
        api.sendJson(ex, 200, out);
    }

    private void send(HttpExchange ex, ApiServer.Session s, String name) throws Exception {
        UUID u = byName(name);
        String text = clean(api.str(api.body(ex), "text"), 500);
        if (text.isEmpty()) throw new StoreException(400, "BAD_REQUEST", "Mesaj boş.");
        limit(s.uuid());
        synchronized (db) {
            if (!follows(s.uuid(), u) || !follows(u, s.uuid())) {
                throw new StoreException(403, "NOT_MUTUAL", "Sohbet için birbirinizi takip etmelisiniz.");
            }
            JsonArray t = thread(s.uuid(), u);
            long at = System.currentTimeMillis();
            if (t.size() > 0) at = Math.max(at, t.get(t.size() - 1).getAsJsonObject().get("at").getAsLong() + 1);
            JsonObject m = new JsonObject();
            m.addProperty("f", s.uuid().toString());
            m.addProperty("t", text);
            m.addProperty("at", at);
            t.add(m);
            while (t.size() > 200) t.remove(0);
            db.save();
        }
        messages(ex, s, name);
    }

    // ------------------------------------------------------------ yorumlar

    private void reviews(HttpExchange ex, ApiServer.Session s, String pid) throws Exception {
        List<JsonObject> rows = new ArrayList<>();
        JsonObject out = new JsonObject();
        synchronized (db) {
            JsonObject all = db.obj("reviews");
            if (all.has(pid)) {
                for (Map.Entry<String, JsonElement> e : all.getAsJsonObject(pid).entrySet()) {
                    UUID u = UUID.fromString(e.getKey());
                    JsonObject r = e.getValue().getAsJsonObject().deepCopy(), bought = db.obj("bought");
                    r.add("user", user(u));
                    r.addProperty("mine", u.equals(s.uuid()));
                    r.addProperty("bought", bought.has(e.getKey()) && bought.getAsJsonObject(e.getKey()).has(pid));
                    rows.add(r);
                }
            }
        }
        rows.sort(Comparator.comparingLong((JsonObject r) -> r.get("at").getAsLong()).reversed());
        JsonArray a = new JsonArray();
        rows.stream().limit(100).forEach(a::add);
        out.add("reviews", a);
        decorate(out, pid);
        api.sendJson(ex, 200, out);
    }

    private void review(HttpExchange ex, ApiServer.Session s) throws Exception {
        JsonObject b = api.body(ex);
        String pid = api.str(b, "product");
        if (store.products().getActive(pid) == null) throw new StoreException(404, "UNKNOWN_PRODUCT", "Ürün bulunamadı.");
        int stars = b.has("stars") ? b.get("stars").getAsInt() : 0;
        if (stars < 1 || stars > 5) throw new StoreException(400, "BAD_STARS", "1 ile 5 arasında yıldız seç.");
        String text = clean(api.str(b, "text"), 400);
        limit(s.uuid());
        synchronized (db) {
            JsonObject r = new JsonObject();
            r.addProperty("stars", stars);
            r.addProperty("text", text);
            r.addProperty("at", System.currentTimeMillis());
            child(db.obj("reviews"), pid).add(s.uuid().toString(), r);
            db.save();
        }
        reviews(ex, s, pid);
    }

    private void deleteReview(HttpExchange ex, ApiServer.Session s) throws Exception {
        JsonObject b = api.body(ex);
        String pid = api.str(b, "product"), who = api.str(b, "user");
        UUID target = who.isEmpty() ? s.uuid() : byName(who);
        if (!target.equals(s.uuid())) api.adminAuth(ex);
        synchronized (db) {
            JsonObject all = db.obj("reviews");
            if (all.has(pid)) all.getAsJsonObject(pid).remove(target.toString());
            db.save();
        }
        reviews(ex, s, pid);
    }
}
