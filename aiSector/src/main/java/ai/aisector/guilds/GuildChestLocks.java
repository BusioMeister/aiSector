package ai.aisector.guilds;

import ai.aisector.SectorPlugin;
import ai.aisector.utils.Messages;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Chest;
import org.bukkit.block.Sign;
import org.bukkit.block.data.type.WallSign;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class GuildChestLocks implements Listener {
    private static final List<BlockFace> SIDES = List.of(BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST);
    private final NamespacedKey ownerKey;
    private final GuildManager guilds;

    GuildChestLocks(SectorPlugin plugin) {
        ownerKey = new NamespacedKey(plugin, "guild_chest_lock");
        guilds = plugin.getGuildManager();
    }

    @EventHandler(ignoreCancelled = true)
    public void change(SignChangeEvent event) {
        if (!(event.getBlock().getState() instanceof Sign sign)) return;
        UUID old = owner(sign);
        if (old != null) {
            event.setCancelled(true);
            return;
        }
        var first = event.line(0);
        if (first == null || !PlainTextComponentSerializer.plainText().serialize(first).strip().equalsIgnoreCase("[LOCK]")) return;
        Block support = attachment(sign);
        if (support == null) return;
        if (!(support.getState() instanceof Chest chest)) return;
        Guild guild = guilds.getGuildByMember(event.getPlayer().getUniqueId());
        UUID player = event.getPlayer().getUniqueId();
        if (guild == null || !guild.allows(player, GuildRank.Right.LOCK_CREATE)
                || parts(chest.getInventory()).stream().anyMatch(part -> !GuildRegionListener.contains(guild, part.getLocation()))
                || !guilds.allowsAt(player, support.getWorld().getName(), support.getX(), support.getZ(), GuildRank.Right.LOCK_CREATE)
                || !locks(chest.getInventory()).isEmpty()) {
            event.setCancelled(true);
            GuildRegionListener.deny(event.getPlayer());
            return;
        }
        sign.getPersistentDataContainer().set(ownerKey, PersistentDataType.STRING, player.toString());
        if (sign.update(false, false)) {
            event.getPlayer().sendMessage(Messages.text("guild-panel.chest-locked"));
        } else event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void open(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) return;
        UUID id = player.getUniqueId();
        for (Chest chest : parts(event.getInventory())) {
            Block block = chest.getBlock();
            if (!guilds.allowsAt(id, block.getWorld().getName(), block.getX(), block.getZ(), GuildRank.Right.CHEST)
                    || locks(chest.getBlockInventory()).stream().anyMatch(owner -> !owner.equals(id)
                    && !guilds.allowsAt(id, block.getWorld().getName(), block.getX(), block.getZ(), GuildRank.Right.LOCK_OPEN))) {
                event.setCancelled(true);
                GuildRegionListener.deny(player);
                return;
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void move(InventoryMoveItemEvent event) {
        if (!locks(event.getSource()).isEmpty() || !locks(event.getDestination()).isEmpty()) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void breakBlock(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (block.getState() instanceof Chest chest && !locks(chest.getInventory()).isEmpty()) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Messages.text("guild-panel.unlock-first"));
        } else if (block.getState() instanceof Sign sign) {
            UUID owner = owner(sign);
            var guild = guilds.getGuildByMember(event.getPlayer().getUniqueId());
            if (owner != null && !owner.equals(event.getPlayer().getUniqueId())
                    && (guild == null || !event.getPlayer().getUniqueId().equals(guild.getOwner())
                    || !GuildRegionListener.contains(guild, block.getLocation()))) {
                event.setCancelled(true);
                GuildRegionListener.deny(event.getPlayer());
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void burn(BlockBurnEvent event) {
        var state = event.getBlock().getState();
        if (state instanceof Sign sign && owner(sign) != null
                || state instanceof Chest chest && !locks(chest.getInventory()).isEmpty()) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void place(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getState() instanceof Chest chest && !locks(chest.getInventory()).isEmpty()) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(Messages.text("guild-panel.unlock-first"));
        }
    }

    private static List<Chest> parts(Inventory inventory) {
        if (inventory instanceof DoubleChestInventory twice) {
            var result = new ArrayList<Chest>(2);
            if (twice.getLeftSide().getHolder() instanceof Chest left) result.add(left);
            if (twice.getRightSide().getHolder() instanceof Chest right) result.add(right);
            return result;
        }
        return inventory.getHolder() instanceof Chest chest ? List.of(chest) : List.of();
    }

    private List<UUID> locks(Inventory inventory) {
        var result = new ArrayList<UUID>();
        for (Chest chest : parts(inventory)) {
            for (BlockFace face : SIDES) {
                appendOwner(chest.getBlock(), face, result);
            }
            appendOwner(chest.getBlock(), BlockFace.UP, result);
        }
        return result;
    }

    private void appendOwner(Block support, BlockFace face, List<UUID> result) {
        if (!(support.getRelative(face).getState() instanceof Sign sign) || !support.equals(attachment(sign))) return;
        UUID owner = owner(sign);
        if (owner != null) result.add(owner);
    }

    private static Block attachment(Sign sign) {
        return switch (sign.getBlockData()) {
            case WallSign wall -> sign.getBlock().getRelative(wall.getFacing().getOppositeFace());
            case org.bukkit.block.data.type.Sign standing -> sign.getBlock().getRelative(BlockFace.DOWN);
            default -> null;
        };
    }

    private UUID owner(Sign sign) {
        String text = sign.getPersistentDataContainer().get(ownerKey, PersistentDataType.STRING);
        if (text == null) return null;
        try { return UUID.fromString(text); }
        catch (IllegalArgumentException invalid) { return null; }
    }
}
