package com.slogin.store;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.slogin.SLogin;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * PayTR iFrame API (1. adim: token alma, 2. adim: bildirim URL dogrulamasi).
 * Kart bilgileri ASLA bu sunucudan gecmez; kullanici PayTR'nin kendi odeme sayfasinda karti girer.
 * NOT: Gercek bir PayTR magaza hesabi olmadan test edilemedi (test_mode ile sandbox'ta denenmeli).
 */
public class PayTrClient {

    private final SLogin plugin;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public PayTrClient(SLogin plugin) {
        this.plugin = plugin;
    }

    private String cfg(String key) {
        return plugin.getConfig().getString("store.card.paytr." + key, "");
    }

    public String getIframeToken(Order o, String userIp) throws Exception {
        String merchantId = cfg("merchant-id");
        String merchantKey = cfg("merchant-key");
        String merchantSalt = cfg("merchant-salt");
        if (merchantId.isBlank() || merchantKey.isBlank() || merchantSalt.isBlank()) {
            throw new IllegalStateException("PayTR anahtarlari config.yml'de eksik.");
        }
        String publicUrl = plugin.getConfig().getString("store.public-url", "").replaceAll("/+$", "");

        long amount = Math.round(o.total * 100.0);
        JsonArray basket = new JsonArray();
        for (Order.Line l : o.lines) {
            JsonArray item = new JsonArray();
            item.add(l.name);
            item.add(String.format(Locale.US, "%.2f", l.price));
            item.add(l.qty);
            basket.add(item);
        }
        String userBasket = Base64.getEncoder().encodeToString(basket.toString().getBytes(StandardCharsets.UTF_8));
        String noInstallment = "1";
        String maxInstallment = "0";
        String currency = "TL";
        String testMode = plugin.getConfig().getBoolean("store.card.paytr.test-mode", true) ? "1" : "0";

        String hashStr = merchantId + userIp + o.id + o.email + amount + userBasket
                + noInstallment + maxInstallment + currency + testMode;
        String token = hmac(hashStr + merchantSalt, merchantKey);

        Map<String, String> f = new LinkedHashMap<>();
        f.put("merchant_id", merchantId);
        f.put("user_ip", userIp);
        f.put("merchant_oid", o.id);
        f.put("email", o.email);
        f.put("payment_amount", String.valueOf(amount));
        f.put("paytr_token", token);
        f.put("user_basket", userBasket);
        f.put("debug_on", testMode);
        f.put("no_installment", noInstallment);
        f.put("max_installment", maxInstallment);
        f.put("user_name", o.playerName);
        f.put("user_address", "Dijital teslimat (Minecraft)");
        f.put("user_phone", o.phone);
        f.put("merchant_ok_url", publicUrl + "/pay/done?ok=1");
        f.put("merchant_fail_url", publicUrl + "/pay/done?ok=0");
        f.put("timeout_limit", "30");
        f.put("currency", currency);
        f.put("test_mode", testMode);
        f.put("lang", "tr");

        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> e : f.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }

        HttpRequest req = HttpRequest.newBuilder(URI.create("https://www.paytr.com/odeme/api/get-token"))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        JsonObject json = JsonParser.parseString(resp.body()).getAsJsonObject();
        if (json.has("status") && "success".equals(json.get("status").getAsString())) {
            return json.get("token").getAsString();
        }
        String reason = json.has("reason") ? json.get("reason").getAsString() : resp.body();
        throw new IllegalStateException("PayTR token hatasi: " + reason);
    }

    /** PayTR bildirim (callback) hash dogrulamasi: base64(HMAC_SHA256(oid + salt + status + total_amount, key)). */
    public boolean verifyCallback(Map<String, String> form) {
        String oid = form.getOrDefault("merchant_oid", "");
        String status = form.getOrDefault("status", "");
        String total = form.getOrDefault("total_amount", "");
        String given = form.getOrDefault("hash", "");
        try {
            String expected = hmac(oid + cfg("merchant-salt") + status + total, cfg("merchant-key"));
            return java.security.MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return false;
        }
    }

    private static String hmac(String data, String key) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return Base64.getEncoder().encodeToString(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }
}
