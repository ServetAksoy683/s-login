package com.slogin.store;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.slogin.SLogin;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Magaza uygulamasi icin kucuk HTTP API'si (JDK'nin dahili HttpServer'i, ek kutuphane yok).
 * Giris: S-Login hesabi (sunucuda /sregister ile kayit olmus olmak sart).
 */
public class ApiServer {

    record Session(UUID uuid, String name, long expires) {
    }

    private static final long TOKEN_TTL_MS = 7L * 24 * 60 * 60 * 1000;
    private static final int MAX_FAILS = 5;
    private static final long FAIL_WINDOW_MS = 10L * 60 * 1000;

    private final SLogin plugin;
    private final StoreService store;
    private final Gson gson = new Gson();
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Deque<Long>> fails = new ConcurrentHashMap<>();
    private HttpServer server;
    private ApiV3 v3;
    private ExecutorService pool;

    public ApiServer(SLogin plugin, StoreService store) {
        this.plugin = plugin;
        this.store = store;
    }

    public void start() {
        v3 = new ApiV3(plugin, store, this);
        String bind = plugin.getConfig().getString("store.bind", "0.0.0.0");
        int port = plugin.getConfig().getInt("store.port", 8080);
        try {
            server = HttpServer.create(new InetSocketAddress(bind, port), 0);
            server.createContext("/", this::handle);
            pool = Executors.newFixedThreadPool(16, r -> {
                Thread t = new Thread(r, "S-Login-Store-API");
                t.setDaemon(true);
                return t;
            });
            server.setExecutor(pool);
            server.start();
            plugin.getLogger().info("Magaza API dinleniyor: " + bind + ":" + port);
        } catch (IOException e) {
            plugin.getLogger().severe("Magaza API baslatilamadi (port dolu ya da izin yok olabilir): " + e.getMessage());
        }
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
        }
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    // ------------------------------------------------------------------ yonlendirme

    private void handle(HttpExchange ex) {
        try {
            ex.getResponseHeaders().add("Access-Control-Allow-Origin", plugin.getConfig().getString("store.cors-origin", "*"));
            ex.getResponseHeaders().add("Access-Control-Allow-Headers", "Authorization, Content-Type");
            ex.getResponseHeaders().add("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            String method = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath();

            if (method.equals("OPTIONS")) {
                ex.sendResponseHeaders(204, -1);
                return;
            }
            route(ex, method, path);
        } catch (StoreException e) {
            trySend(ex, e.status(), error(e.code(), e.getMessage()));
        } catch (Exception e) {
            plugin.getLogger().warning("Magaza API hatasi: " + e);
            trySend(ex, 500, error("SERVER_ERROR", "Sunucu hatası."));
        } finally {
            ex.close();
        }
    }

    private void route(HttpExchange ex, String method, String path) throws Exception {
        boolean get = method.equals("GET");
        boolean post = method.equals("POST");

        if (v3.route(ex, method, path)) {
            return;
        }
        if (get && path.equals("/api/info")) {
            sendJson(ex, 200, info());
        } else if (get && path.equals("/api/products")) {
            sendJson(ex, 200, productsJson());
        } else if (post && path.equals("/api/login")) {
            login(ex);
        } else if (get && path.equals("/api/me")) {
            Session s = auth(ex);
            JsonObject o = new JsonObject();
            o.addProperty("username", s.name());
            o.addProperty("admin", store.isAdmin(s.uuid(), s.name()));
            o.addProperty("online", Bukkit.getPlayer(s.uuid()) != null);
            o.addProperty("canCommands", allowCommands());
            Double bal = store.coins().balanceOrNull(s.uuid());
            if (bal != null) {
                o.addProperty("balance", bal);
            }
            sendJson(ex, 200, o);
        } else if (get && path.equals("/api/balance")) {
            Session s = auth(ex);
            JsonObject o = new JsonObject();
            Double bal = store.coins().balanceOrNull(s.uuid());
            if (bal != null) {
                o.addProperty("balance", bal);
            }
            sendJson(ex, 200, o);
        } else if (post && path.equals("/api/orders")) {
            createOrder(ex);
        } else if (get && path.equals("/api/orders")) {
            Session s = auth(ex);
            JsonArray arr = new JsonArray();
            for (Order o : store.orders().forPlayer(s.uuid(), 30)) {
                JsonObject oj = orderJson(o, false);
                if (o.recipient != null && o.recipient.equals(s.uuid())) oj.addProperty("giftFrom", o.playerName);
                arr.add(oj);
            }
            JsonObject out = new JsonObject();
            out.add("orders", arr);
            sendJson(ex, 200, out);
        } else if (get && path.startsWith("/api/orders/")) {
            Session s = auth(ex);
            Order o = store.orders().get(path.substring("/api/orders/".length()));
            if (o == null || !(o.uuid.equals(s.uuid()) || s.uuid().equals(o.recipient))) {
                throw new StoreException(404, "NOT_FOUND", "Sipariş bulunamadı.");
            }
            sendJson(ex, 200, orderJson(o, false));
        } else if (post && path.equals("/api/paytr/callback")) {
            paytrCallback(ex);
        } else if (get && path.startsWith("/mock/") && path.endsWith("/ok")) {
            mockPay(ex, path);
        } else if (get && path.equals("/pay/done")) {
            payDone(ex);
        } else if (get && path.equals("/api/admin/orders")) {
            Session s = adminAuth(ex);
            String status = queryParam(ex, "status", Order.PENDING_CASH);
            JsonArray arr = new JsonArray();
            for (Order o : store.orders().withStatus(status.equals("ALL") ? null : status, 100)) {
                arr.add(orderJson(o, true));
            }
            JsonObject out = new JsonObject();
            out.add("orders", arr);
            sendJson(ex, 200, out);
        } else if (post && path.startsWith("/api/admin/orders/")) {
            Session s = adminAuth(ex);
            String[] seg = path.split("/");
            if (seg.length != 6) {
                throw new StoreException(404, "NOT_FOUND", "Bulunamadı.");
            }
            Order o = store.orders().get(seg[4]);
            if (o == null) {
                throw new StoreException(404, "NOT_FOUND", "Sipariş bulunamadı.");
            }
            boolean ok;
            if (seg[5].equals("approve")) {
                ok = store.markPaid(o, "admin:" + s.name());
            } else if (seg[5].equals("reject")) {
                ok = store.reject(o, "admin:" + s.name());
            } else {
                throw new StoreException(404, "NOT_FOUND", "Bulunamadı.");
            }
            if (!ok) {
                throw new StoreException(409, "ALREADY_HANDLED", "Bu sipariş zaten işlenmiş.");
            }
            sendJson(ex, 200, orderJson(o, true));
        } else if (get && path.equals("/api/admin/products")) {
            adminAuth(ex);
            ProductEditor ed = editor();
            JsonArray arr = new JsonArray();
            for (Product p : store.products().allProducts()) {
                arr.add(ed.toJson(p));
            }
            JsonObject out = new JsonObject();
            out.add("products", arr);
            out.add("categories", categoriesJson());
            sendJson(ex, 200, out);
        } else if (post && path.equals("/api/admin/products")) {
            adminAuth(ex);
            Product p = editor().parse(body(ex));
            Product old = store.products().getAny(p.id);
            store.products().upsertProduct(p);
            if (old != null && !old.image.equals(p.image)) {
                deleteImageIfUnused(old.image);
            }
            sendJson(ex, 200, editor().toJson(p));
        } else if (post && path.startsWith("/api/admin/products/") && path.endsWith("/delete")) {
            adminAuth(ex);
            String id = path.substring("/api/admin/products/".length(), path.length() - "/delete".length());
            Product old = store.products().getAny(id);
            if (old == null) {
                throw new StoreException(404, "NOT_FOUND", "Ürün bulunamadı.");
            }
            if (store.orders().hasOpenOrdersFor(id)) {
                throw new StoreException(409, "OPEN_ORDERS", "Bu ürün için bekleyen sipariş var. Önce ürünü pasife al.");
            }
            store.products().deleteProduct(id);
            deleteImageIfUnused(old.image);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            sendJson(ex, 200, out);
        } else if (post && path.equals("/api/admin/categories")) {
            adminAuth(ex);
            ProductManager.Category c = editor().parseCategory(body(ex));
            ProductManager.Category old = store.products().getCategory(c.key);
            store.products().upsertCategory(c);
            if (old != null && old.image != null && !old.image.equals(c.image)) {
                deleteImageIfUnused(old.image);
            }
            sendJson(ex, 200, editor().categoryJson(c));
        } else if (post && path.startsWith("/api/admin/categories/") && path.endsWith("/delete")) {
            adminAuth(ex);
            String key = path.substring("/api/admin/categories/".length(), path.length() - "/delete".length());
            ProductManager.Category old = store.products().getCategory(key);
            if (old == null) {
                throw new StoreException(404, "NOT_FOUND", "Kategori bulunamadı.");
            }
            if (!store.products().deleteCategory(key)) {
                throw new StoreException(409, "CATEGORY_NOT_EMPTY", "Bu kategoride ürün var. Önce ürünleri başka kategoriye taşı.");
            }
            deleteImageIfUnused(old.image);
            JsonObject out = new JsonObject();
            out.addProperty("ok", true);
            sendJson(ex, 200, out);
        } else if (post && path.equals("/api/admin/upload")) {
            adminAuth(ex);
            upload(ex);
        } else if (get && path.startsWith("/img/")) {
            serveImage(ex, path.substring("/img/".length()));
        } else {
            throw new StoreException(404, "NOT_FOUND", "Bulunamadı.");
        }
    }

    // ------------------------------------------------------------------ yonetici yardimcilari

    private boolean allowCommands() {
        return plugin.getConfig().getBoolean("store.allow-command-products", true);
    }

    private ProductEditor editor() {
        return new ProductEditor(store.products(), allowCommands());
    }

    private JsonArray categoriesJson() {
        ProductEditor ed = editor();
        JsonArray cats = new JsonArray();
        for (ProductManager.Category c : store.products().categories()) {
            cats.add(ed.categoryJson(c));
        }
        return cats;
    }

    /** Hicbir urun/kategori kullanmiyorsa resim dosyasini siler. */
    private void deleteImageIfUnused(String name) {
        if (name == null || name.isEmpty() || !ProductEditor.IMAGE_NAME.matcher(name).matches()) {
            return;
        }
        for (Product p : store.products().allProducts()) {
            if (name.equals(p.image)) return;
        }
        for (ProductManager.Category c : store.products().categories()) {
            if (name.equals(c.image)) return;
        }
        new File(store.products().imagesDir(), name).delete();
    }

    private void upload(HttpExchange ex) throws Exception {
        JsonObject b = body(ex, 950_000);
        String data = str(b, "data");
        int comma = data.indexOf(',');
        if (data.startsWith("data:") && comma > 0) {
            data = data.substring(comma + 1);
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(data.trim());
        } catch (IllegalArgumentException e) {
            throw new StoreException(400, "BAD_IMAGE", "Resim okunamadı.");
        }
        int maxKb = plugin.getConfig().getInt("store.max-image-kb", 512);
        if (bytes.length > maxKb * 1024) {
            throw new StoreException(413, "TOO_LARGE", "Resim çok büyük (en fazla " + maxKb + " KB).");
        }
        String ext = imageExt(bytes);
        if (ext == null) {
            throw new StoreException(400, "BAD_IMAGE", "Sadece PNG, JPG veya WEBP yüklenebilir.");
        }
        File dir = store.products().imagesDir();
        File[] existing = dir.listFiles();
        if (existing != null && existing.length >= 300) {
            throw new StoreException(400, "TOO_MANY_IMAGES", "Çok fazla resim yüklenmiş, kullanılmayanları sil.");
        }
        byte[] rnd = new byte[8];
        random.nextBytes(rnd);
        StringBuilder hex = new StringBuilder();
        for (byte x : rnd) hex.append(String.format("%02x", x));
        String name = hex + "." + ext;
        Files.write(new File(dir, name).toPath(), bytes);
        JsonObject out = new JsonObject();
        out.addProperty("image", name);
        sendJson(ex, 200, out);
    }

    private String imageExt(byte[] b) {
        if (b.length < 12) return null;
        if ((b[0] & 0xFF) == 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) return "png";
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "jpg";
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "webp";
        return null;
    }

    private void serveImage(HttpExchange ex, String name) throws Exception {
        if (!ProductEditor.IMAGE_NAME.matcher(name).matches()) {
            throw new StoreException(404, "NOT_FOUND", "Bulunamadı.");
        }
        File f = new File(store.products().imagesDir(), name);
        if (!f.isFile()) {
            throw new StoreException(404, "NOT_FOUND", "Bulunamadı.");
        }
        byte[] data = Files.readAllBytes(f.toPath());
        String type = name.endsWith(".png") ? "image/png" : name.endsWith(".webp") ? "image/webp" : "image/jpeg";
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "public, max-age=86400");
        ex.sendResponseHeaders(200, data.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(data);
        }
    }

    // ------------------------------------------------------------------ uc noktalar

    private JsonObject info() {
        JsonObject o = new JsonObject();
        o.addProperty("name", plugin.getConfig().getString("store.name", "Wild MC Store"));
        o.addProperty("online", Bukkit.getOnlinePlayers().size());
        String provider = plugin.getConfig().getString("store.card.provider", "disabled").toLowerCase(Locale.ROOT);
        o.addProperty("card", !provider.equals("disabled"));
        o.addProperty("cash", plugin.getConfig().getBoolean("store.cash.enabled", true));
        JsonArray cats = new JsonArray();
        for (ProductManager.Category c : store.products().categories()) {
            JsonObject co = new JsonObject();
            co.addProperty("key", c.key);
            co.addProperty("label", c.label);
            co.addProperty("icon", c.icon);
            co.addProperty("image", c.image == null ? "" : c.image);
            cats.add(co);
        }
        o.add("categories", cats);
        JsonObject coin = new JsonObject();
        coin.addProperty("enabled", store.coins().available());
        coin.addProperty("symbol", store.coins().symbol());
        coin.addProperty("name", store.coins().coinName());
        o.add("coin", coin);
        o.add("worlds", gson.toJsonTree(store.products().worlds()));
        o.add("news", gson.toJsonTree(store.products().news()));
        v3.info(o);
        return o;
    }

    private JsonObject productsJson() {
        JsonArray arr = new JsonArray();
        for (Product p : store.products().activeProducts()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", p.id);
            o.addProperty("category", p.category);
            o.addProperty("name", p.name);
            o.addProperty("price", p.price);
            o.addProperty("currency", p.currency);
            o.addProperty("altPrice", p.altPrice);
            o.addProperty("icon", p.icon);
            o.addProperty("color", p.color);
            o.addProperty("short", p.shortDesc);
            o.addProperty("description", p.description);
            o.addProperty("featured", p.featured);
            o.addProperty("image", p.image == null ? "" : p.image);
            JsonArray d = new JsonArray();
            for (String s : p.details) d.add(s);
            o.add("details", d);
            v3.social.decorate(o, p.id);
            arr.add(o);
        }
        JsonObject out = new JsonObject();
        out.add("products", arr);
        return out;
    }

    private void login(HttpExchange ex) throws Exception {
        JsonObject b = body(ex);
        String username = str(b, "username").trim();
        String password = str(b, "password");
        if (username.isEmpty() || password.isEmpty() || username.length() > 32 || password.length() > 128) {
            throw new StoreException(400, "BAD_REQUEST", "Kullanıcı adı ve şifre gerekli.");
        }
        String ip = clientIp(ex);
        String userKey = "u:" + username.toLowerCase(Locale.ROOT);
        String ipKey = "i:" + ip;
        long wait = Math.max(lockedFor(userKey), lockedFor(ipKey));
        if (wait > 0) {
            throw new StoreException(429, "LOCKED", "Çok fazla hatalı deneme. " + (wait / 60000 + 1) + " dk sonra tekrar dene.");
        }

        UUID uuid = plugin.accounts().findUuidByName(username);
        if (uuid == null) {
            recordFail(userKey, ipKey);
            throw new StoreException(404, "NOT_REGISTERED",
                    "Bu kullanıcı sunucuda kayıtlı değil. Önce sunucuya girip /sregister ile kayıt ol.");
        }
        if (plugin.accounts().needsNewPassword(uuid)) {
            throw new StoreException(403, "RESET_REQUIRED",
                    "Şifren sıfırlanmış. Sunucuya girip yeni şifre belirle (/schange, /sconfirm).");
        }
        if (!plugin.accounts().checkPassword(uuid, password)) {
            recordFail(userKey, ipKey);
            throw new StoreException(401, "WRONG_PASSWORD", "Şifre yanlış.");
        }
        fails.remove(userKey);

        Session session = new Session(uuid, plugin.accounts().getName(uuid), 0);
        JsonObject challenge = v3.challenge(session);
        if (challenge != null) {
            sendJson(ex, 200, challenge);
            return;
        }
        finishLogin(ex, session);
    }

    void finishLogin(HttpExchange ex, Session who) throws IOException {
        long now = System.currentTimeMillis();
        sessions.values().removeIf(x -> x.expires() < now);
        String token = newToken();
        sessions.put(token, new Session(who.uuid(), who.name(), now + TOKEN_TTL_MS));

        JsonObject out = new JsonObject();
        out.addProperty("token", token);
        out.addProperty("username", who.name());
        out.addProperty("admin", store.isAdmin(who.uuid(), who.name()));
        sendJson(ex, 200, out);
    }

    void checkLocked(HttpExchange ex, String username) throws StoreException {
        long wait = Math.max(lockedFor("u:" + username.toLowerCase(Locale.ROOT)), lockedFor("i:" + clientIp(ex)));
        if (wait > 0) {
            throw new StoreException(429, "LOCKED", "Çok fazla hatalı deneme. " + (wait / 60000 + 1) + " dk sonra tekrar dene.");
        }
    }

    void failed(HttpExchange ex, String username) {
        recordFail("u:" + username.toLowerCase(Locale.ROOT), "i:" + clientIp(ex));
    }

    void checkPasswordLimited(HttpExchange ex, Session s, String password) throws StoreException {
        checkLocked(ex, s.name());
        if (password.isEmpty() || password.length() > 128 || !plugin.accounts().checkPassword(s.uuid(), password)) {
            failed(ex, s.name());
            throw new StoreException(403, "WRONG_PASSWORD", "Şifre yanlış.");
        }
    }

    private void createOrder(HttpExchange ex) throws Exception {
        Session s = auth(ex);
        JsonObject b = body(ex);
        String method = str(b, "method").toLowerCase(Locale.ROOT);
        String email = str(b, "email").trim();
        String phone = str(b, "phone").replaceAll("[^0-9+]", "");

        List<StoreService.ReqItem> items = new ArrayList<>();
        if (b.has("items") && b.get("items").isJsonArray()) {
            for (JsonElement el : b.getAsJsonArray("items")) {
                JsonObject io = el.getAsJsonObject();
                items.add(new StoreService.ReqItem(str(io, "id"), io.has("qty") ? io.get("qty").getAsInt() : 1));
            }
        }

        if (method.equals("card")) {
            if (email.length() < 5 || !email.contains("@") || email.length() > 100) {
                throw new StoreException(400, "BAD_EMAIL", "Kart ödemesi için geçerli bir e-posta gir.");
            }
            if (phone.length() < 10 || phone.length() > 15) {
                throw new StoreException(400, "BAD_PHONE", "Kart ödemesi için geçerli bir telefon numarası gir.");
            }
        }

        String giftTo = str(b, "giftTo").trim();
        Order o = store.createOrder(s.uuid(), s.name(), items, method, email, phone, giftTo);
        JsonObject out = new JsonObject();

        if (method.equals("card")) {
            String provider = plugin.getConfig().getString("store.card.provider", "disabled").toLowerCase(Locale.ROOT);
            String publicUrl = plugin.getConfig().getString("store.public-url", "").replaceAll("/+$", "");
            try {
                if (provider.equals("paytr")) {
                    String token = store.paytr().getIframeToken(o, clientIp(ex));
                    out.addProperty("paymentUrl", "https://www.paytr.com/odeme/guvenli/" + token);
                } else if (provider.equals("mock")) {
                    out.addProperty("paymentUrl", publicUrl + "/mock/" + o.id + "/ok");
                } else {
                    throw new IllegalStateException("Bilinmeyen kart sağlayıcısı: " + provider);
                }
            } catch (Exception e) {
                plugin.getLogger().warning("Odeme sayfasi olusturulamadi (" + o.id + "): " + e.getMessage());
                store.fail(o);
                throw new StoreException(502, "PAYMENT_ERROR", "Ödeme sayfası açılamadı, biraz sonra tekrar dene.");
            }
        }
        out.add("order", orderJson(o, false));
        sendJson(ex, 200, out);
    }

    private void paytrCallback(HttpExchange ex) throws Exception {
        String raw = new String(ex.getRequestBody().readNBytes(65536), StandardCharsets.UTF_8);
        Map<String, String> form = parseForm(raw);
        if (!store.paytr().verifyCallback(form)) {
            plugin.getLogger().warning("PayTR bildirimi gecersiz hash ile geldi: " + form.get("merchant_oid"));
            sendText(ex, 400, "PAYTR notification failed: bad hash");
            return;
        }
        Order o = store.orders().get(form.get("merchant_oid"));
        if (o != null && Order.PENDING_CARD.equals(o.status)) {
            if ("success".equals(form.get("status"))) {
                long expected = Math.round(o.total * 100.0);
                long got = Long.parseLong(form.getOrDefault("total_amount", "0"));
                if (got < expected) {
                    plugin.getLogger().warning("PayTR tutar uyusmuyor: siparis " + o.id + " beklenen " + expected + " gelen " + got);
                    store.fail(o);
                } else {
                    store.markPaid(o, "paytr");
                }
            } else {
                store.fail(o);
            }
        }
        sendText(ex, 200, "OK");
    }

    private void mockPay(HttpExchange ex, String path) throws Exception {
        if (!"mock".equals(plugin.getConfig().getString("store.card.provider", "disabled"))) {
            throw new StoreException(404, "NOT_FOUND", "Bulunamadı.");
        }
        String id = path.substring("/mock/".length(), path.length() - "/ok".length());
        Order o = store.orders().get(id);
        boolean ok = o != null && Order.PENDING_CARD.equals(o.status) && store.markPaid(o, "mock");
        sendHtml(ex, doneHtml(ok));
    }

    private void payDone(HttpExchange ex) throws Exception {
        sendHtml(ex, doneHtml("1".equals(queryParam(ex, "ok", "1"))));
    }

    private String doneHtml(boolean ok) {
        return "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<body style='font-family:sans-serif;text-align:center;padding:40px;background:#111;color:#eee'>"
                + "<h2>" + (ok ? "Ödeme alındı" : "Ödeme tamamlanamadı") + "</h2>"
                + "<p>Uygulamaya dönebilirsin.</p>"
                + "<script>try{parent.postMessage({type:'wmc-pay',ok:" + ok + "},'*')}catch(e){}</script></body>";
    }

    // ------------------------------------------------------------------ yardimcilar

    Session auth(HttpExchange ex) throws StoreException {
        String h = ex.getRequestHeaders().getFirst("Authorization");
        if (h == null || !h.startsWith("Bearer ")) {
            throw new StoreException(401, "UNAUTHORIZED", "Giriş yapmalısın.");
        }
        Session s = sessions.get(h.substring(7).trim());
        if (s == null || s.expires() < System.currentTimeMillis()) {
            throw new StoreException(401, "UNAUTHORIZED", "Oturum süresi doldu, tekrar giriş yap.");
        }
        return s;
    }

    Session adminAuth(HttpExchange ex) throws StoreException {
        Session s = auth(ex);
        if (!store.isAdmin(s.uuid(), s.name())) {
            throw new StoreException(403, "FORBIDDEN", "Bu işlem için yetkin yok.");
        }
        return s;
    }

    private JsonObject orderJson(Order o, boolean admin) {
        JsonObject j = new JsonObject();
        j.addProperty("id", o.id);
        j.addProperty("status", o.status);
        j.addProperty("method", o.method);
        j.addProperty("total", o.total);
        j.addProperty("currency", o.currency);
        j.addProperty("created", o.created);
        j.addProperty("paidAt", o.paidAt);
        j.addProperty("delivered", o.delivered);
        JsonArray lines = new JsonArray();
        for (Order.Line l : o.lines) {
            JsonObject lo = new JsonObject();
            lo.addProperty("id", l.productId);
            lo.addProperty("name", l.name);
            lo.addProperty("qty", l.qty);
            lo.addProperty("price", l.price);
            lines.add(lo);
        }
        j.add("lines", lines);
        if (!o.note.isEmpty()) j.addProperty("note", o.note);
        if (o.recipient != null) j.addProperty("giftTo", o.recipientName);
        if (admin) {
            j.addProperty("player", o.playerName);
            j.addProperty("email", o.email);
            j.addProperty("phone", o.phone);
        }
        return j;
    }

    private JsonObject error(String code, String message) {
        JsonObject o = new JsonObject();
        o.addProperty("error", code);
        o.addProperty("message", message);
        return o;
    }

    JsonObject body(HttpExchange ex) throws Exception {
        return body(ex, 65536);
    }

    JsonObject body(HttpExchange ex, int limit) throws Exception {
        byte[] raw = ex.getRequestBody().readNBytes(limit + 1);
        if (raw.length > limit) {
            throw new StoreException(413, "TOO_LARGE", "İstek çok büyük.");
        }
        try {
            JsonElement el = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            return el.getAsJsonObject();
        } catch (Exception e) {
            throw new StoreException(400, "BAD_JSON", "Geçersiz istek.");
        }
    }

    String str(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    private String newToken() {
        byte[] b = new byte[32];
        random.nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private String clientIp(HttpExchange ex) {
        if (plugin.getConfig().getBoolean("store.trust-proxy", false)) {
            String cf = ex.getRequestHeaders().getFirst("CF-Connecting-IP");
            if (cf != null && !cf.isBlank()) return cf.trim();
            String xf = ex.getRequestHeaders().getFirst("X-Forwarded-For");
            if (xf != null && !xf.isBlank()) return xf.split(",")[0].trim();
        }
        return ex.getRemoteAddress().getAddress().getHostAddress();
    }

    private void recordFail(String... keys) {
        long now = System.currentTimeMillis();
        for (String k : keys) {
            Deque<Long> q = fails.computeIfAbsent(k, x -> new ArrayDeque<>());
            synchronized (q) {
                q.addLast(now);
                while (!q.isEmpty() && now - q.peekFirst() > FAIL_WINDOW_MS) q.pollFirst();
            }
        }
    }

    /** Kilitliyse kalan sure (ms), degilse 0. */
    private long lockedFor(String key) {
        Deque<Long> q = fails.get(key);
        if (q == null) return 0;
        long now = System.currentTimeMillis();
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > FAIL_WINDOW_MS) q.pollFirst();
            if (q.size() >= MAX_FAILS) {
                return FAIL_WINDOW_MS - (now - q.peekFirst());
            }
        }
        return 0;
    }

    String queryParam(HttpExchange ex, String key, String def) {
        String q = ex.getRequestURI().getRawQuery();
        if (q == null) return def;
        String v = parseForm(q).get(key);
        return v == null || v.isEmpty() ? def : v;
    }

    private Map<String, String> parseForm(String raw) {
        Map<String, String> m = new HashMap<>();
        for (String pair : raw.split("&")) {
            int i = pair.indexOf('=');
            if (i <= 0) continue;
            m.put(URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
        }
        return m;
    }

    void sendJson(HttpExchange ex, int status, JsonObject json) throws IOException {
        send(ex, status, "application/json; charset=utf-8", json.toString());
    }

    private void sendText(HttpExchange ex, int status, String text) throws IOException {
        send(ex, status, "text/plain; charset=utf-8", text);
    }

    private void sendHtml(HttpExchange ex, String html) throws IOException {
        send(ex, 200, "text/html; charset=utf-8", html);
    }

    private void send(HttpExchange ex, int status, String type, String body) throws IOException {
        byte[] data = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(status, data.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(data);
        }
    }

    private void trySend(HttpExchange ex, int status, JsonObject json) {
        try {
            sendJson(ex, status, json);
        } catch (Exception ignored) {
            // yanit zaten gonderilmis olabilir
        }
    }
}
