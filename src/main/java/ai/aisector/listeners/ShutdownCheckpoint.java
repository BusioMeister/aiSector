package ai.aisector.listeners;

import ai.aisector.SectorPlugin;
import ai.aisector.shared.net.SectorQuery;
import ai.aisector.task.TeleportWarmupRegistry;
import ai.aisector.utils.BukkitTaskScheduler;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockCookEvent;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryPickupItemEvent;
import org.bukkit.event.player.*;
import redis.clients.jedis.JedisPubSub;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class ShutdownCheckpoint extends JedisPubSub implements Listener {
    public static final String CHANNEL = "aisector:shutdown:checkpoint";
    private final SectorPlugin plugin;
    private final String sector;
    private UUID draining;
    private boolean saving;

    public ShutdownCheckpoint(SectorPlugin plugin) {
        this.plugin = plugin;
        sector = plugin.getConfig().getString("this-sector-name", "");
    }

    public boolean draining() { return draining != null; }

    @Override public void onMessage(String channel, String message) {
        if (!CHANNEL.equals(channel) || message == null || message.length() > 44) return;
        String[] fields = message.split(":", 2);
        if (fields.length != 2) return;
        final UUID id;
        try { id = UUID.fromString(fields[1]); }
        catch (IllegalArgumentException invalid) { return; }
        BukkitTaskScheduler.execute(plugin, () -> {
            switch (fields[0]) {
                case "freeze" -> {
                    try {
                        if (freeze(id)) acknowledge(id, "freeze:" + sector, "ready");
                    } catch (RuntimeException error) {
                        plugin.getLogger().warning("Could not freeze sector for shutdown: " + error);
                        acknowledge(id, "freeze:" + sector, "failed");
                    }
                }
                case "save" -> {
                    if (plugin.usesNettyForSectorData() && !id.equals(draining)) {
                        acknowledge(id, sector, "failed");
                    } else if (freeze(id) && !saving) {
                        saving = true;
                        prepare(id, System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15));
                    }
                }
                case "cancel" -> { if (id.equals(draining)) clear(); }
            }
        });
    }

    private boolean freeze(UUID id) {
        if (draining != null) return draining.equals(id);
        draining = id;
        Bukkit.getScheduler().runTaskLater(plugin, () -> { if (id.equals(draining)) clear(); }, 2400L);
        plugin.suspendCombatForShutdown();
        Bukkit.getOnlinePlayers().forEach(player -> {
            TeleportWarmupRegistry.cancelWarmup(player);
            player.closeInventory();
        });
        return true;
    }

    private void prepare(UUID id, long deadline) {
        if (!id.equals(draining)) return;
        if (Bukkit.getOnlinePlayers().stream().anyMatch(player -> plugin.getUserManager().getUser(player) == null
                || plugin.getUserManager().isArriving(player) || plugin.getUserManager().isTransferPending(player)
                || TeleportWarmupRegistry.isExecuting(player))) {
            if (System.nanoTime() >= deadline) {
                finish(id, new IllegalStateException("Player data still in transit"));
            } else {
                Bukkit.getScheduler().runTaskLater(plugin, () -> prepare(id, deadline), 5L);
            }
            return;
        }
        try {
            Bukkit.getOnlinePlayers().forEach(Player::closeInventory);
            Bukkit.getServer().savePlayers();
            for (var world : Bukkit.getWorlds()) world.save(true);
            CompletableFuture.allOf(plugin.getUserManager().checkpoint(), plugin.getGuildManager().checkpoint(),
                    plugin.getGeneratorManager().checkpoint(), plugin.pendingDeathBackups())
                    .whenComplete((ignored, error) -> BukkitTaskScheduler.execute(plugin, () -> finish(id, error)));
        } catch (RuntimeException error) {
            finish(id, error);
        }
    }

    private void finish(UUID id, Throwable error) {
        if (!id.equals(draining)) return;
        if (error != null) plugin.getLogger().warning("Shutdown checkpoint " + id + " failed: " + error);
        acknowledge(id, sector, error == null ? "saved" : "failed");
    }

    private void acknowledge(UUID id, String field, String state) {
        if (plugin.usesNettyForSectorData()) {
            plugin.querySector(SectorQuery.Kind.SHUTDOWN_ACK, (field.startsWith("freeze:") ? "freeze:" : "save:") + id + ":" + state)
                    .exceptionally(error -> {
                        plugin.getLogger().warning("Could not acknowledge shutdown checkpoint " + id + ": " + error);
                        return null;
                    });
            return;
        }
        plugin.getRedisManager().executeAsync(jedis -> {
            String key = CHANNEL + ":" + id;
            jedis.hset(key, field, state);
            jedis.expire(key, 120);
            return null;
        }).exceptionally(error -> {
            plugin.getLogger().warning("Could not acknowledge shutdown checkpoint " + id + ": " + error);
            return null;
        });
    }

    private void clear() {
        draining = null;
        saving = false;
    }

    @EventHandler(priority = EventPriority.HIGHEST) public void teleport(PlayerTeleportEvent e) {
        // Let an already-arriving session finish landing before the checkpoint.
        if (draining() && (!plugin.getUserManager().isArriving(e.getPlayer())
                || e.getCause() != PlayerTeleportEvent.TeleportCause.PLUGIN)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void portal(PlayerPortalEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void mount(EntityMountEvent e) {
        if (draining() && e.getEntity() instanceof Player) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST) public void command(PlayerCommandPreprocessEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void interact(PlayerInteractEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void interactEntity(PlayerInteractEntityEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void damage(EntityDamageEvent e) {
        if (draining() && (e.getEntity() instanceof Player || e.getDamageSource().getCausingEntity() instanceof Player)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void open(InventoryOpenEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void inventoryMove(InventoryMoveItemEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void inventoryPickup(InventoryPickupItemEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void cook(BlockCookEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void crafter(CrafterCraftEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void food(FoodLevelChangeEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void bucketFill(PlayerBucketFillEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST) public void bucketEmpty(PlayerBucketEmptyEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void click(InventoryClickEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void drag(InventoryDragEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void drop(PlayerDropItemEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void swap(PlayerSwapHandItemsEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void consume(PlayerItemConsumeEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void pickup(EntityPickupItemEvent e) {
        if (draining() && e.getEntity() instanceof Player) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST) public void place(BlockPlaceEvent e) { if (draining()) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST) public void destroy(BlockBreakEvent e) { if (draining()) e.setCancelled(true); }
}
