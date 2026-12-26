package com.slogin.store;

import org.bukkit.entity.Player;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Calisan BattlePass eklentisiyle (com.Lino.battlePass) konusur. Derleme bagimliligi olmasin diye
 * yansima (reflection) kullanir. TUM metotlar sunucunun ana is parcaciginda cagrilmalidir.
 */
public class BattlePassLive {

    private final Object plugin;

    public BattlePassLive(Object plugin) {
        this.plugin = plugin;
    }

    private static Object call(Object target, String name, Object... args) throws Exception {
        for (Method m : target.getClass().getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == args.length) return m.invoke(target, args);
        }
        throw new NoSuchMethodException(name);
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getField(name);
        return f.get(target);
    }

    private Object players() throws Exception {
        return call(plugin, "getPlayerDataManager");
    }

    /** Oyuncunun eklenti bellegindeki verisi; yoksa null. */
    public Object data(UUID uuid) throws Exception {
        return call(players(), "getPlayerData", uuid);
    }

    public int level(Object data) throws Exception {
        return (Integer) field(data, "level");
    }

    public int xp(Object data) throws Exception {
        return (Integer) field(data, "xp");
    }

    public boolean premium(Object data) throws Exception {
        return (Boolean) field(data, "hasPremium");
    }

    @SuppressWarnings("unchecked")
    public Set<Integer> claimed(Object data, boolean premium) throws Exception {
        return (Set<Integer>) field(data, premium ? "claimedPremiumRewards" : "claimedFreeRewards");
    }

    private void save(UUID uuid) throws Exception {
        Object pdm = players();
        call(pdm, "markForSave", uuid);
        call(pdm, "savePlayer", uuid);
    }

    /** Oyundaki oyuncuya odulu eklentinin kendi koduyla verir (/battlepass ile ayni). */
    public boolean claim(Player player, Object data, int level, boolean premium) throws Exception {
        Object rewards = call(plugin, "getRewardManager");
        Map<?, ?> byLevel = (Map<?, ?>) call(rewards, premium ? "getPremiumRewardsByLevel" : "getFreeRewardsByLevel");
        List<?> list = (List<?>) byLevel.get(level);
        if (list == null || list.isEmpty()) return false;
        call(rewards, "claimRewards", player, data, list, level, premium);
        if (!claimed(data, premium).contains(level)) return false;
        save(player.getUniqueId());
        return true;
    }

    /** Oyundan yeni cikmis (verisi hala bellekte) oyuncu icin: odulu alindi isaretle ve kaydet. */
    public void mark(UUID uuid, Object data, int level, boolean premium) throws Exception {
        claimed(data, premium).add(level);
        save(uuid);
    }
}
