package com.slogin.store;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.slogin.SLogin;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** BattlePass eklentisinin dosyalarini ve SQLite veritabanini okur (odul tanimlari + oyuncu ilerlemesi). */
public class BattlePass {

    private static final Pattern ORAXEN = Pattern.compile("^oraxen give <player> ([a-z0-9_]+)(?: (\\d+))?$");

    public static class Reward {
        public String name;
        public String command = "";
        public String material = "";
        public int amount = 1;
        public String oraxen = "";
        public String serialized = "";
    }

    private final SLogin plugin;

    public BattlePass(SLogin plugin) {
        this.plugin = plugin;
    }

    private File root() {
        String p = plugin.getConfig().getString("store.battlepass.folder", "");
        if (p != null && !p.isBlank()) return new File(p);
        return new File(plugin.getDataFolder().getAbsoluteFile().getParentFile(), "BattlePass");
    }

    private File db() {
        return new File(root(), "Database/battlepass.db");
    }

    public boolean available() {
        return new File(root(), "BattlePassFREE.yml").isFile() && db().isFile();
    }

    public int xpPerLevel() {
        return Math.max(1, YamlConfiguration.loadConfiguration(new File(root(), "config.yml")).getInt("experience.xp-per-level", 200));
    }

    private Reward reward(ConfigurationSection s) {
        Reward r = new Reward();
        r.command = s.getString("command", "");
        r.material = s.getString("material", "");
        r.amount = Math.max(1, s.getInt("amount", 1));
        r.serialized = s.getString("serialized-item", "");
        Matcher m = ORAXEN.matcher(r.command.trim());
        if (m.matches()) {
            r.oraxen = m.group(1);
            if (m.group(2) != null) r.amount = Integer.parseInt(m.group(2));
        }
        String display = s.getString("display", "");
        if (!display.isEmpty()) r.name = OraxenCatalog.strip(display);
        else if (!r.material.isEmpty()) r.name = r.amount + "x " + pretty(r.material);
        else r.name = "Özel eşya";
        if (r.material.isEmpty()) {
            Matcher st = Pattern.compile("^(?:stowny shared|minecraft:give|give) <player> ([A-Za-z_:]+)").matcher(r.command);
            if (st.find()) r.material = st.group(1).replace("minecraft:", "").toUpperCase();
        }
        return r;
    }

    private static String pretty(String material) {
        StringBuilder sb = new StringBuilder();
        for (String w : material.toLowerCase().split("_")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
        }
        return sb.toString();
    }

    public List<Reward> rewards(boolean premium, int level) {
        List<Reward> out = new ArrayList<>();
        File f = new File(root(), premium ? "BattlePassPREMIUM.yml" : "BattlePassFREE.yml");
        ConfigurationSection s = YamlConfiguration.loadConfiguration(f).getConfigurationSection("level-" + level);
        if (s == null) return out;
        ConfigurationSection items = s.getConfigurationSection("items");
        if (items != null) {
            for (String k : items.getKeys(false)) {
                ConfigurationSection c = items.getConfigurationSection(k);
                if (c != null) out.add(reward(c));
            }
        } else {
            out.add(reward(s));
        }
        return out;
    }

    private int maxLevel(YamlConfiguration... ys) {
        int max = 1;
        for (YamlConfiguration y : ys) {
            for (String k : y.getKeys(false)) {
                if (k.startsWith("level-")) {
                    try {
                        max = Math.max(max, Integer.parseInt(k.substring(6)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        return max;
    }

    private Connection open() throws Exception {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ignored) {
        }
        Connection c = DriverManager.getConnection("jdbc:sqlite:" + db().getAbsolutePath());
        try (Statement st = c.createStatement()) {
            st.execute("PRAGMA busy_timeout=3000");
        }
        return c;
    }

    private static Set<Integer> levels(String csv) {
        Set<Integer> out = new LinkedHashSet<>();
        if (csv == null) return out;
        for (String p : csv.split(",")) {
            try {
                out.add(Integer.parseInt(p.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return out;
    }

    public static class State {
        public int level = 1;
        public int xp;
        public boolean premium;
        public Set<Integer> free = new LinkedHashSet<>();
        public Set<Integer> prem = new LinkedHashSet<>();
        public boolean exists;
    }

    public State state(UUID uuid) throws Exception {
        State s = new State();
        try (Connection c = open();
             PreparedStatement ps = c.prepareStatement(
                     "SELECT xp,level,claimed_free,claimed_premium,has_premium FROM players WHERE uuid=?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet r = ps.executeQuery()) {
                if (r.next()) {
                    s.exists = true;
                    s.xp = r.getInt(1);
                    s.level = Math.max(1, r.getInt(2));
                    s.free = levels(r.getString(3));
                    s.prem = levels(r.getString(4));
                    s.premium = r.getBoolean(5);
                }
            }
        }
        return s;
    }

    /** Odul alindi olarak isaretler. Sadece oyuncu oyunda DEGILKEN cagrilir. */
    public boolean markClaimed(UUID uuid, boolean premium, int level) throws Exception {
        String col = premium ? "claimed_premium" : "claimed_free";
        try (Connection c = open()) {
            String old;
            try (PreparedStatement ps = c.prepareStatement("SELECT " + col + " FROM players WHERE uuid=?")) {
                ps.setString(1, uuid.toString());
                try (ResultSet r = ps.executeQuery()) {
                    if (!r.next()) return false;
                    old = r.getString(1);
                }
            }
            Set<Integer> set = levels(old);
            if (!set.add(level)) return false;
            StringBuilder sb = new StringBuilder();
            for (int v : set) {
                if (sb.length() > 0) sb.append(',');
                sb.append(v);
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE players SET " + col + "=? WHERE uuid=?")) {
                ps.setString(1, sb.toString());
                ps.setString(2, uuid.toString());
                return ps.executeUpdate() == 1;
            }
        }
    }

    public JsonObject json(UUID uuid) throws Exception {
        JsonObject out = new JsonObject();
        State st = state(uuid);
        YamlConfiguration f = YamlConfiguration.loadConfiguration(new File(root(), "BattlePassFREE.yml"));
        YamlConfiguration p = YamlConfiguration.loadConfiguration(new File(root(), "BattlePassPREMIUM.yml"));
        int per = xpPerLevel();
        out.addProperty("level", st.level);
        out.addProperty("xp", st.xp % per);
        out.addProperty("xpPerLevel", per);
        out.addProperty("premium", st.premium);
        out.addProperty("season", plugin.getConfig().getString("store.battlepass.season", "Sezon 3"));
        out.addProperty("seasonName", plugin.getConfig().getString("store.battlepass.season-name", "Noel Sezonu"));
        int max = maxLevel(f, p);
        JsonArray levels = new JsonArray();
        for (int lv = 1; lv <= max; lv++) {
            JsonObject l = new JsonObject();
            l.addProperty("level", lv);
            l.add("free", rewardJson(rewards(false, lv)));
            l.add("premium", rewardJson(rewards(true, lv)));
            l.addProperty("freeClaimed", st.free.contains(lv));
            l.addProperty("premiumClaimed", st.prem.contains(lv));
            levels.add(l);
        }
        out.add("levels", levels);

        JsonArray missions = new JsonArray();
        try (Connection c = open()) {
            try (Statement s = c.createStatement();
                 ResultSet r = s.executeQuery("SELECT end_date FROM season_data LIMIT 1")) {
                if (r.next()) out.addProperty("seasonEnd", r.getString(1));
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT d.name,d.required,d.xp_reward,COALESCE(m.progress,0) FROM daily_missions d "
                            + "LEFT JOIN missions m ON m.uuid=? AND m.date=d.date AND (m.mission=d.name OR m.mission=CAST(d.id AS TEXT)) "
                            + "WHERE d.date=(SELECT MAX(date) FROM daily_missions) ORDER BY d.id")) {
                ps.setString(1, uuid.toString());
                try (ResultSet r = ps.executeQuery()) {
                    while (r.next()) {
                        JsonObject m = new JsonObject();
                        int req = r.getInt(2);
                        m.addProperty("name", OraxenCatalog.strip(r.getString(1)).replace("<amount>", String.valueOf(req)));
                        m.addProperty("required", req);
                        m.addProperty("xp", r.getInt(3));
                        m.addProperty("progress", Math.min(req, r.getInt(4)));
                        missions.add(m);
                    }
                }
            }
        } catch (Exception e) {
            plugin.getLogger().warning("BattlePass gorevleri okunamadi: " + e.getMessage());
        }
        out.add("missions", missions);
        return out;
    }

    private JsonArray rewardJson(List<Reward> list) {
        JsonArray a = new JsonArray();
        for (Reward r : list) {
            JsonObject o = new JsonObject();
            o.addProperty("name", r.name);
            o.addProperty("material", r.material);
            o.addProperty("oraxen", r.oraxen);
            o.addProperty("amount", r.amount);
            a.add(o);
        }
        return a;
    }
}
