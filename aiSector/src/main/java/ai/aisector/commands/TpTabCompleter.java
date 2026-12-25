package ai.aisector.commands;

import ai.aisector.sectors.player.GlobalPlayerManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

public class TpTabCompleter implements TabCompleter {

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if ("send".equalsIgnoreCase(command.getName()) && args.length == 2) {
            String partialSector = args[1].toLowerCase(Locale.ROOT);
            return List.of("Spawn", "GameWest", "GameEast").stream()
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(partialSector))
                    .collect(Collectors.toList());
        }
        if (args.length == 1) {
            String partialName = args[0].toLowerCase(Locale.ROOT);
            // Filtruj globalną listę graczy z naszego managera
            return GlobalPlayerManager.getGlobalPlayerList().stream()
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(partialName))
                    .collect(Collectors.toList());
        }
        return null; // Zwróć null, aby Minecraft pokazał domyślną listę graczy online na tym serwerze
    }
}
