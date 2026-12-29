package com.slogin.store;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.slogin.SLogin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** appdata.json: tema, duyurular, hikayeler, 2FA, gunluk giris, koleksiyon ayarlari. */
public class AppData {

    private final SLogin plugin;
    private final File file;
    private JsonObject root = new JsonObject();

    public AppData(SLogin plugin) {
        this(plugin, "appdata.json");
    }

    public AppData(SLogin plugin, String fileName) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), fileName);
    }

    public synchronized void load() {
        root = new JsonObject();
        if (!file.isFile()) return;
        try {
            root = JsonParser.parseString(Files.readString(file.toPath(), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (Exception e) {
            plugin.getLogger().severe("" + file.getName() + " okunamadi, yedeklendi: " + e.getMessage());
            file.renameTo(new File(file.getParentFile(), file.getName() + ".bozuk." + System.currentTimeMillis()));
        }
    }

    public synchronized void save() {
        try {
            plugin.getDataFolder().mkdirs();
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            Files.writeString(tmp.toPath(), new Gson().toJson(root), StandardCharsets.UTF_8);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLogger().warning(file.getName() + " kaydedilemedi: " + e.getMessage());
        }
    }

    /** Degisiklik yapilacaksa cagiran taraf synchronized(data) kullanir ve save() cagirir. */
    public synchronized JsonObject obj(String key) {
        if (!root.has(key) || !root.get(key).isJsonObject()) root.add(key, new JsonObject());
        return root.getAsJsonObject(key);
    }

    public synchronized JsonArray arr(String key) {
        if (!root.has(key) || !root.get(key).isJsonArray()) root.add(key, new JsonArray());
        return root.getAsJsonArray(key);
    }

    public synchronized void set(String key, JsonArray value) {
        root.add(key, value);
    }

    public synchronized String str(String key, String def) {
        return root.has(key) && root.get(key).isJsonPrimitive() ? root.get(key).getAsString() : def;
    }

    public synchronized void put(String key, String value) {
        root.addProperty(key, value);
    }
}
