package ai.aisector.guilds;

import ai.aisector.SectorPlugin;
import ai.aisector.utils.Messages;
import org.bukkit.FluidCollisionMode;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Barrel;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.persistence.PersistentDataType;

final class GuildStorage implements Listener {
    private enum Kind {
        STORAGE(GuildRank.Right.STORAGE), COLLECTION(GuildRank.Right.COLLECTIONS);

        final GuildRank.Right withdrawal;
        Kind(GuildRank.Right withdrawal) { this.withdrawal = withdrawal; }
    }

    private final GuildManager guilds;
    private final NamespacedKey key;

    GuildStorage(SectorPlugin plugin) {
        guilds = plugin.getGuildManager();
        key = key(plugin);
    }

    void configure(Player player, boolean collection, String[] args) {
        Kind kind = collection ? Kind.COLLECTION : Kind.STORAGE;
        if (args.length != 2 || !(args[1].equalsIgnoreCase("ustaw") || args[1].equalsIgnoreCase("zamknij"))) {
            player.sendMessage(Messages.text("guild-panel.storage-usage", args[0]));
            return;
        }
        var hit = player.rayTraceBlocks(5, FluidCollisionMode.NEVER);
        if (hit == null || hit.getHitBlock() == null || !(hit.getHitBlock().getState() instanceof Barrel barrel)) {
            player.sendMessage(Messages.text("guild-panel.storage-usage", args[0]));
            return;
        }
        Guild guild = owner(barrel);
        var right = collection ? GuildRank.Right.COLLECTIONS : GuildRank.Right.STORAGE_CONFIGURE;
        if (!allowed(player, guild, right)) {
            GuildRegionListener.deny(player);
            return;
        }
        var pdc = barrel.getPersistentDataContainer();
        boolean closing = args[1].equalsIgnoreCase("zamknij");
        if (closing) {
            if (!binding(guild, kind).equals(marker(barrel)) || !barrel.getInventory().isEmpty()
                    || !barrel.getInventory().getViewers().isEmpty()) {
                player.sendMessage(Messages.text("guild-panel.storage-empty-first"));
                return;
            }
            pdc.remove(key);
        } else {
            if (marker(barrel) != null || !barrel.getInventory().isEmpty() || !barrel.getInventory().getViewers().isEmpty()) {
                player.sendMessage(Messages.text("guild-panel.storage-empty-first"));
                return;
            }
            pdc.set(key, PersistentDataType.STRING, binding(guild, kind));
        }
        if (barrel.update(false, false)) {
            player.sendMessage(Messages.text(closing ? "guild-panel.storage-closed" : "guild-panel.storage-created"));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void open(InventoryOpenEvent event) {
        Barrel barrel = barrel(event.getInventory());
        if (barrel == null) return;
        Guild guild = owner(barrel);
        if (!(event.getPlayer() instanceof Player player) || !isMember(player, guild) || kind(barrel, guild) == null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        Barrel barrel = barrel(top);
        if (barrel == null || !(event.getWhoClicked() instanceof Player player)) return;
        Guild guild = owner(barrel);
        Kind kind = kind(barrel, guild);
        if (!isMember(player, guild) || kind == null) {
            event.setCancelled(true);
        } else if (!allowed(player, guild, kind.withdrawal)) {
            InventoryAction action = event.getAction();
            boolean safeDeposit = action == InventoryAction.PLACE_ALL || action == InventoryAction.PLACE_ONE
                    || action == InventoryAction.PLACE_SOME || action == InventoryAction.NOTHING;
            if (event.getClickedInventory() == top ? !safeDeposit
                    : action == InventoryAction.COLLECT_TO_CURSOR || action == InventoryAction.UNKNOWN) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void drag(org.bukkit.event.inventory.InventoryDragEvent event) {
        Barrel barrel = barrel(event.getView().getTopInventory());
        if (barrel == null || !(event.getWhoClicked() instanceof Player player)) return;
        Guild guild = owner(barrel);
        if (!isMember(player, guild) || kind(barrel, guild) == null) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void move(InventoryMoveItemEvent event) {
        if (barrel(event.getSource()) != null || barrel(event.getDestination()) != null) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void breakBarrel(BlockBreakEvent event) {
        if (!(event.getBlock().getState() instanceof Barrel barrel) || marker(barrel) == null) return;
        // Old bindings may be cleared after the cuboid is dissolved.
        if (owner(barrel) != null) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Messages.text("guild-panel.storage-empty-first"));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void burn(BlockBurnEvent event) {
        if (event.getBlock().getState() instanceof Barrel barrel && marker(barrel) != null && owner(barrel) != null) {
            event.setCancelled(true);
        }
    }

    static boolean isManaged(Inventory inventory, SectorPlugin plugin) {
        return inventory.getHolder(false) instanceof Barrel snapshot
                && snapshot.getBlock().getState() instanceof Barrel current
                && current.getPersistentDataContainer().has(key(plugin), PersistentDataType.STRING);
    }

    private static NamespacedKey key(SectorPlugin plugin) { return new NamespacedKey(plugin, "guild_storage"); }

    private Guild owner(Barrel barrel) {
        return guilds.getAllGuilds().stream()
                .filter(guild -> GuildRegionListener.contains(guild, barrel.getLocation())).findFirst().orElse(null);
    }

    private boolean isMember(Player player, Guild guild) {
        return guilds.isReady() && guild != null && !guilds.permissionsRefreshing(guild.getTag())
                && !guilds.isPersistencePending(guild.getTag()) && guild.getMembers().contains(player.getUniqueId());
    }

    private boolean allowed(Player player, Guild guild, GuildRank.Right right) {
        return isMember(player, guild) && guild.allows(player.getUniqueId(), right);
    }

    private String marker(Barrel barrel) {
        return barrel.getPersistentDataContainer().get(key, PersistentDataType.STRING);
    }

    private Barrel barrel(Inventory inventory) {
        if (!(inventory.getHolder(false) instanceof Barrel snapshot)) return null;
        if (!(snapshot.getBlock().getState() instanceof Barrel current)) return null;
        return marker(current) == null ? null : current;
    }

    private Kind kind(Barrel barrel, Guild guild) {
        if (guild == null) return null;
        String marker = marker(barrel);
        for (Kind kind : Kind.values()) {
            if (binding(guild, kind).equals(marker)) return kind;
        }
        return null;
    }

    private static String binding(Guild guild, Kind kind) {
        return guild.getPersistenceGeneration() + ":" + kind.name();
    }
}
