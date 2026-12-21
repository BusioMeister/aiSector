package ai.aisector.commands;

import ai.aisector.utils.Messages;

import ai.aisector.shared.database.PrivateMessagePreferences;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import ai.aisector.utils.BukkitTaskScheduler;

public class WyjebaneCommand implements CommandExecutor {
    private final JavaPlugin plugin;
    private final PrivateMessagePreferences mongo;

    public WyjebaneCommand(JavaPlugin plugin, PrivateMessagePreferences mongo) {
        this.plugin = plugin;
        this.mongo = mongo;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(Messages.text("wyjebane-command.tej-komendy-moze-uzyc-tylko-gracz"));
            return true;
        }
        Player player = (Player) sender;
        var result = mongo.toggle(player.getUniqueId());
        result.whenComplete((disabled, error) -> BukkitTaskScheduler.execute(plugin, () -> {
                    if (!player.isOnline()) return;
                    if (error != null) {
                        player.sendMessage(Messages.text("wyjebane-command.nie-udalo-sie-zmienic-ustawien-prywatnych-wiadomosci"));
                    } else if (Boolean.TRUE.equals(disabled)) {
                        player.sendMessage(Messages.text("wyjebane-command.od-teraz-masz-wyjebane"));
                    } else {
                        player.sendMessage(Messages.text("wyjebane-command.od-teraz-nie-masz-wyjebane"));
                    }
                }));
        return true;
    }
}
