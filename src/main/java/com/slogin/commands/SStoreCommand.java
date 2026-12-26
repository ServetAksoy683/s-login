package com.slogin.commands;

import com.slogin.SLogin;
import com.slogin.store.Order;
import com.slogin.store.StoreService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

/** /sstore list | approve <id> | reject <id> | info <id> | reload  (sadece yetkili) */
public class SStoreCommand implements CommandExecutor {

    private final SLogin plugin;

    public SStoreCommand(SLogin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player p && !p.isOp() && !p.hasPermission("slogin.admin")) {
            sender.sendMessage(plugin.lang().get("no-permission"));
            return true;
        }
        StoreService store = plugin.store();
        if (store == null) {
            sender.sendMessage(plugin.lang().get("store-disabled"));
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(plugin.lang().get("store-usage"));
            return true;
        }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "list" -> {
                List<Order> pending = store.orders().withStatus(Order.PENDING_CASH, 20);
                sender.sendMessage(plugin.lang().get("store-list-header"));
                if (pending.isEmpty()) {
                    sender.sendMessage(plugin.lang().get("store-list-empty"));
                }
                for (Order o : pending) {
                    sender.sendMessage(Component.text("#" + o.id + "  " + o.playerName + "  " + o.summary()
                            + "  " + StoreService.formatTl(o.total) + " TL", NamedTextColor.GRAY));
                }
            }
            case "approve", "reject", "info" -> {
                if (args.length < 2) {
                    sender.sendMessage(plugin.lang().get("store-usage"));
                    return true;
                }
                Order o = store.orders().get(args[1].replace("#", ""));
                if (o == null) {
                    sender.sendMessage(plugin.lang().get("store-not-found", "%id%", args[1]));
                    return true;
                }
                String by = "oyun:" + sender.getName();
                if (args[0].equalsIgnoreCase("approve")) {
                    boolean ok = store.markPaid(o, by);
                    sender.sendMessage(plugin.lang().get(ok ? "store-approved" : "store-already", "%id%", o.id));
                } else if (args[0].equalsIgnoreCase("reject")) {
                    boolean ok = store.reject(o, by);
                    sender.sendMessage(plugin.lang().get(ok ? "store-rejected" : "store-already", "%id%", o.id));
                } else {
                    sender.sendMessage(Component.text("#" + o.id + " | " + o.playerName + " | " + o.method + " | "
                            + o.status + " | " + o.summary() + " | " + StoreService.formatTl(o.total) + " TL"
                            + (o.email.isEmpty() ? "" : " | " + o.email + " " + o.phone), NamedTextColor.GRAY));
                }
            }
            case "reload" -> {
                store.reloadProducts();
                plugin.reloadConfig();
                plugin.lang().reload();
                sender.sendMessage(plugin.lang().get("store-reloaded"));
            }
            default -> sender.sendMessage(plugin.lang().get("store-usage"));
        }
        return true;
    }
}
