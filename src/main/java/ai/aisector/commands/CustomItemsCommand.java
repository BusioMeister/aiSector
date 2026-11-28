package ai.aisector.commands;

import ai.aisector.SectorPlugin;
import ai.aisector.cobblex.CobbleXItems;
import ai.aisector.generators.GeneratorItems;
import ai.aisector.generators.GeneratorType;
import ai.aisector.guilds.GuildTools;
import ai.aisector.utils.Messages;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public final class CustomItemsCommand implements CommandExecutor, Listener {
    private static final String PERMISSION = "aisector.command.customitems";
    private final SectorPlugin plugin;
    private final GuildTools guildTools;

    public CustomItemsCommand(SectorPlugin plugin, GuildTools guildTools) {
        this.plugin = plugin;
        this.guildTools = guildTools;
    }

    private static final class Catalog implements InventoryHolder {
        private final UUID viewer;
        private final Inventory inventory;

        Catalog(Player player, List<ItemStack> items) {
            viewer = player.getUniqueId();
            // Three icons per row, with an empty border around the catalog.
            int rows = (items.size() + 2) / 3;
            inventory = Bukkit.createInventory(this, (rows + 2) * 9, Component.text(Messages.text("custom-items.title")));
            for (int index = 0; index < items.size(); index++) {
                inventory.setItem(11 + (index / 3) * 9 + (index % 3) * 2, items.get(index));
            }
        }

        @Override
        public Inventory getInventory() { return inventory; }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Messages.text("custom-items.players-only"));
            return true;
        }
        if (args.length != 0) return false;
        if (!canUse(player)) return true;
        List<ItemStack> items = new ArrayList<>();
        for (GeneratorType type : GeneratorType.values()) items.add(GeneratorItems.createItemForType(plugin, type));
        items.add(CobbleXItems.createCobbleX(plugin, 1));
        items.addAll(guildTools.createToolItems());
        player.openInventory(new Catalog(player, items).getInventory());
        return true;
    }

    @EventHandler(ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder(false) instanceof Catalog catalog)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !catalog.viewer.equals(player.getUniqueId())
                || event.getClick() != ClickType.LEFT || !canUse(player)) return;
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= catalog.inventory.getSize()) return;
        ItemStack item = catalog.inventory.getItem(slot);
        if (item != null && !player.getInventory().addItem(item.clone()).isEmpty()) {
            player.sendMessage(Messages.text("custom-items.inventory-full"));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false) instanceof Catalog) event.setCancelled(true);
    }

    private boolean canUse(Player player) {
        return player.hasPermission(PERMISSION) && !plugin.isShutdownDraining()
                && !plugin.getUserManager().isArriving(player) && !plugin.getUserManager().isTransferPending(player)
                && !plugin.isCombatTagged(player);
    }
}
