package com.slogin.store;

import com.slogin.SLogin;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Oyun ici bakiye (Vault -> Essentials). Uygulamada "sikke" (varsayilan simge W) olarak gosterilir.
 * Ekonomi islemleri HTTP thread'inde degil, sunucunun ana thread'inde yapilir.
 */
public class CoinService {

    private final SLogin plugin;
    private Economy economy;

    public CoinService(SLogin plugin) {
        this.plugin = plugin;
    }

    private synchronized Economy economy() {
        if (economy == null && plugin.getServer().getPluginManager().getPlugin("Vault") != null) {
            RegisteredServiceProvider<Economy> p = plugin.getServer().getServicesManager().getRegistration(Economy.class);
            if (p != null) {
                economy = p.getProvider();
                plugin.getLogger().info("Magaza bakiyesi baglandi: " + economy.getName());
            }
        }
        return economy;
    }

    public boolean available() {
        return plugin.getConfig().getBoolean("store.coin.enabled", true) && economy() != null;
    }

    public String symbol() {
        return plugin.getConfig().getString("store.coin.symbol", "W");
    }

    public String coinName() {
        return plugin.getConfig().getString("store.coin.name", "Wild Sikke");
    }

    /** Bakiye; ekonomi yoksa ya da hata olursa null. */
    public Double balanceOrNull(UUID uuid) {
        if (!available()) {
            return null;
        }
        try {
            return onMain(() -> economy().getBalance(offline(uuid)));
        } catch (StoreException e) {
            return null;
        }
    }

    /** Bakiyeden duser. Yetersizse false. */
    public boolean withdraw(UUID uuid, double amount) throws StoreException {
        if (!available()) {
            throw new StoreException(503, "COIN_DISABLED", "Bakiye ile ödeme şu an kullanılamıyor.");
        }
        return onMain(() -> {
            OfflinePlayer p = offline(uuid);
            if (!economy().has(p, amount)) {
                return false;
            }
            return economy().withdrawPlayer(p, amount).transactionSuccess();
        });
    }

    private OfflinePlayer offline(UUID uuid) {
        return Bukkit.getOfflinePlayer(uuid);
    }

    private <T> T onMain(Supplier<T> task) throws StoreException {
        CompletableFuture<T> f = new CompletableFuture<>();
        Bukkit.getGlobalRegionScheduler().run(plugin, t -> {
            try {
                f.complete(task.get());
            } catch (Throwable e) {
                f.completeExceptionally(e);
            }
        });
        try {
            return f.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new StoreException(503, "ECONOMY_ERROR", "Bakiye işlemi yapılamadı, biraz sonra tekrar dene.");
        }
    }
}
