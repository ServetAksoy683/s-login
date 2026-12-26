package com.slogin.managers;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.UUID;

/**
 * accounts.yml icinde her oyuncu icin: isim, tuz (salt) ve sifre hash'i tutar.
 * Sifreler asla duz metin olarak saklanmaz; SHA-256(tuz + sifre) kullanilir.
 * Tum metodlar synchronized: HTTP (mağaza) isteklerini ayri thread'den gelse de veri bozulmaz.
 */
public class AccountManager {

    private final JavaPlugin plugin;
    private final File file;
    private YamlConfiguration data;
    private final SecureRandom random = new SecureRandom();

    public AccountManager(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "accounts.yml");
        load();
    }

    private void load() {
        if (!file.exists()) {
            plugin.getDataFolder().mkdirs();
            data = new YamlConfiguration();
            return;
        }
        data = YamlConfiguration.loadConfiguration(file);
    }

    public synchronized void save() {
        try {
            plugin.getDataFolder().mkdirs();
            data.save(file);
        } catch (IOException e) {
            plugin.getLogger().warning("accounts.yml kaydedilemedi: " + e.getMessage());
        }
    }

    public synchronized boolean hasAccount(UUID uuid) {
        return data.contains("accounts." + uuid);
    }

    public synchronized boolean needsNewPassword(UUID uuid) {
        return data.getBoolean("accounts." + uuid + ".needs-new-password", false);
    }

    /** Kayitli tum oyuncu adlari (hediye gonderme listesi). */
    public synchronized java.util.List<String> allNames() {
        java.util.List<String> out = new java.util.ArrayList<>();
        ConfigurationSection section = data.getConfigurationSection("accounts");
        if (section == null) {
            return out;
        }
        for (String key : section.getKeys(false)) {
            String stored = section.getString(key + ".name");
            if (stored != null) {
                out.add(stored);
            }
        }
        return out;
    }

    /** Kullanici adindan (buyuk/kucuk harf fark etmez) hesabin UUID'sini bulur; yoksa null. */
    public synchronized UUID findUuidByName(String name) {
        ConfigurationSection section = data.getConfigurationSection("accounts");
        if (section == null || name == null) {
            return null;
        }
        for (String key : section.getKeys(false)) {
            String stored = section.getString(key + ".name");
            if (stored != null && stored.equalsIgnoreCase(name)) {
                try {
                    return UUID.fromString(key);
                } catch (IllegalArgumentException ignored) {
                    // bozuk anahtar
                }
            }
        }
        return null;
    }

    public synchronized String getName(UUID uuid) {
        return data.getString("accounts." + uuid + ".name");
    }

    /** Oyuncu ismini degistirdiyse kayitli ismi gunceller. */
    public synchronized void updateName(UUID uuid, String name) {
        if (hasAccount(uuid) && !name.equals(data.getString("accounts." + uuid + ".name"))) {
            data.set("accounts." + uuid + ".name", name);
            save();
        }
    }

    public synchronized void register(UUID uuid, String name, String password) {
        String salt = generateSalt();
        String hash = hash(password, salt);

        data.set("accounts." + uuid + ".name", name);
        data.set("accounts." + uuid + ".salt", salt);
        data.set("accounts." + uuid + ".hash", hash);
        data.set("accounts." + uuid + ".needs-new-password", false);
        save();
    }

    public synchronized boolean checkPassword(UUID uuid, String password) {
        String salt = data.getString("accounts." + uuid + ".salt");
        String storedHash = data.getString("accounts." + uuid + ".hash");
        if (salt == null || storedHash == null) {
            return false;
        }
        return MessageDigest.isEqual(
                hash(password, salt).getBytes(StandardCharsets.UTF_8),
                storedHash.getBytes(StandardCharsets.UTF_8));
    }

    public synchronized void updatePassword(UUID uuid, String newPassword) {
        String salt = generateSalt();
        String hash = hash(newPassword, salt);

        data.set("accounts." + uuid + ".salt", salt);
        data.set("accounts." + uuid + ".hash", hash);
        data.set("accounts." + uuid + ".needs-new-password", false);
        save();
    }

    public synchronized void markNeedsNewPassword(UUID uuid) {
        data.set("accounts." + uuid + ".needs-new-password", true);
        save();
    }

    private String generateSalt() {
        byte[] bytes = new byte[16];
        random.nextBytes(bytes);
        return bytesToHex(bytes);
    }

    private String hash(String password, String salt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt.getBytes(StandardCharsets.UTF_8));
            byte[] hashed = digest.digest(password.getBytes(StandardCharsets.UTF_8));
            return bytesToHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algoritmasi bulunamadi", e);
        }
    }

    private String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
