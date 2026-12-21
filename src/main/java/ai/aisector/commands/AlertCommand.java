package ai.aisector.commands;

import ai.aisector.utils.Messages;

import ai.aisector.SectorPlugin;
import ai.aisector.shared.net.SectorQuery;
import ai.aisector.utils.BukkitTaskScheduler;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;

public class AlertCommand implements CommandExecutor {

    private final SectorPlugin plugin;

    public AlertCommand(SectorPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("aisector.command.alert")) {
            sender.sendMessage(Messages.text("alert-command.nie-masz-uprawnien"));
            return true;
        }
        if (args.length == 0) {
            sender.sendMessage(Messages.text("alert-command.uzycie-alert"));
            return true;
        }

        String message = String.join(" ", args);
        if (message.length() > 256) {
            sender.sendMessage(Messages.text("alert-command.ogloszenie-moze-miec-maksymalnie-256-znakow"));
            return true;
        }
        String formattedMessage = Messages.text("alert-command.format", message);
        var publication = plugin.publishSectorNotice(SectorQuery.Kind.ALERT, formattedMessage);
        publication.whenComplete((subscribers, error) -> BukkitTaskScheduler.execute(plugin, () -> {
            if (sender instanceof org.bukkit.entity.Player player && !player.isOnline()) return;
            if (error != null) {
                sender.sendMessage(Messages.text("alert-command.nie-udalo-sie-wyslac-ogloszenia"));
            } else if (subscribers == null || subscribers == 0) {
                sender.sendMessage(Messages.text("alert-command.ogloszenie-nie-dotarlo-do-zadnego-odbiorcy"));
            } else {
                sender.sendMessage(Messages.text("alert-command.ogloszenie-zostalo-wyslane-do-sieci"));
            }
        }));
        return true;
    }
}
