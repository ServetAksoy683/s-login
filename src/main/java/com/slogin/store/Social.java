package com.slogin.store;

import com.google.gson.*;
import com.sun.net.httpserver.HttpExchange;
import java.time.*;
import java.util.*;

/** POST /api/social : profil, takip, sohbet, yorum ve satis sayisi. */
class Social {
    private static final Instant DAILY_END = Instant.parse("2027-01-10T21:00:00Z"); // 11 Ocak 00:00 TR
    private final StoreService store;
    private final ApiServer api;
    private final Map<String, Long> last = new HashMap<>();

    Social(StoreService store, ApiServer api) { this.store = store; this.api = api; }

    private static JsonObject obj(JsonObject p, String k) {
        if (!p.has(k)) p.add(k, new JsonObject());
        return p.getAsJsonObject(k);
    }
    private static JsonArray arr(JsonObject p, String k) {
        if (!p.has(k)) p.add(k, new JsonArray());
        return p.getAsJsonArray(k);
    }
    private static String str(JsonObject b, String k, int max) {
        String s = b.has(k) ? b.get(k).getAsString().trim() : "";
        return s.length() > max ? s.substring(0, max) : s;
    }

    boolean route(HttpExchange ex, String method, String path) throws Exception {
        if (path.equals("/api/daily/claim") && !Instant.now().isBefore(DAILY_END))
            throw new StoreException(403, "ENDED", "Günlük giriş etkinliği sona erdi.");
        if (!method.equals("POST") || !path.equals("/api/social")) return false;
        ApiServer.Session s = api.auth(ex);
        JsonObject b = api.body(ex, 5_000);
        String me = s.name(), act = str(b, "do", 10), to = str(b, "to", 40);
        JsonObject out = new JsonObject();
        AppData data = store.data();
        synchronized (data) {
            JsonObject root = data.obj("social"), users = obj(root, "users"), follows = obj(root, "follows");
            JsonObject mine = obj(users, me);
            boolean mutual = arr(follows, me).contains(new JsonPrimitive(to)) && arr(follows, to).contains(new JsonPrimitive(me));
            if (act.equals("profile")) {
                mine.addProperty("a", Math.max(0, Math.min(7, b.get("a").getAsInt())));
                mine.addProperty("f", Math.max(0, Math.min(15, b.get("f").getAsInt())));
                data.save();
            } else if (act.equals("follow")) {
                if (!users.has(to) || to.equals(me)) throw new StoreException(404, "NOT_FOUND", "Kullanıcı bulunamadı.");
                JsonArray f = arr(follows, me);
                if (!f.remove(new JsonPrimitive(to))) f.add(to);
                data.save();
            } else if (act.equals("chat")) {
                if (!mutual) throw new StoreException(403, "NOT_MUTUAL", "Sohbet için birbirinizi takip etmelisiniz.");
                String key = me.compareTo(to) < 0 ? me + "|" + to : to + "|" + me;
                JsonArray msgs = arr(obj(root, "msgs"), key);
                String text = str(b, "text", 300);
                if (!text.isEmpty()) {
                    long now = System.currentTimeMillis();
                    if (now - last.getOrDefault(me, 0L) < 700) throw new StoreException(429, "SLOW", "Biraz yavaş yaz.");
                    last.put(me, now);
                    JsonObject m = new JsonObject();
                    m.addProperty("from", me);
                    m.addProperty("text", text);
                    msgs.add(m);
                    while (msgs.size() > 100) msgs.remove(0);
                    data.save();
                }
                out.add("msgs", msgs.deepCopy());
            } else if (act.equals("product")) {
                JsonObject reviews = obj(obj(root, "reviews"), to);
                if (b.has("stars")) {
                    JsonObject r = new JsonObject();
                    r.addProperty("s", Math.max(1, Math.min(5, b.get("stars").getAsInt())));
                    r.addProperty("t", str(b, "text", 200));
                    reviews.add(me, r);
                    data.save();
                }
                long sold = 0;
                for (String st : new String[]{Order.PAID, Order.DELIVERED})
                    for (Order o : store.orders().withStatus(st, Integer.MAX_VALUE))
                        for (Order.Line l : o.lines) if (to.equals(l.productId)) sold += l.qty;
                out.addProperty("sold", sold);
                out.add("reviews", reviews.deepCopy());
            }
            JsonArray list = new JsonArray();
            for (String n : users.keySet()) {
                if (n.equals(me)) continue;
                JsonObject u = users.getAsJsonObject(n).deepCopy();
                u.addProperty("name", n);
                u.addProperty("followed", arr(follows, me).contains(new JsonPrimitive(n)));
                u.addProperty("follower", arr(follows, n).contains(new JsonPrimitive(me)));
                list.add(u);
            }
            out.add("users", list);
        }
        api.sendJson(ex, 200, out);
        return true;
    }
}
