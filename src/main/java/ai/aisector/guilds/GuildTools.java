package ai.aisector.guilds;

import ai.aisector.SectorPlugin;
import ai.aisector.utils.BukkitTaskScheduler;
import ai.aisector.utils.Messages;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Sorts;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bson.Document;
import org.bukkit.Bukkit;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.concurrent.TimeUnit;
import java.util.HashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class GuildTools implements Listener, CommandExecutor {
    public static final String WAYPOINT_CHANNEL = "aisector:guild:waypoint";
    private static final String HISTORY_COLLECTION = "guild_block_history";
    private static final long WAYPOINT_MILLIS = 60_000L;
    private record Waypoint(String generation, UUID sender, String identity, String sector, String world,
                            int x, int y, int z, long expires) {}
    private enum Tool {
        FOSA(Material.MUD, "Kopacz fosy", GuildRank.Right.TRENCH),
        BOY(Material.CRYING_OBSIDIAN, "BoyFarmer", GuildRank.Right.BOY),
        SAND(Material.RED_SAND, "SandFarmer", GuildRank.Right.SAND_FARMER);

        final Material item;
        final String label;
        final GuildRank.Right right;
        Tool(Material item, String label, GuildRank.Right right) {
            this.item = item;
            this.label = label;
            this.right = right;
        }
    }

    private final SectorPlugin plugin;
    private final GuildManager guilds;
    private final GuildRegionListener protection;
    private final NamespacedKey toolKey;
    private final String sector;
    private final GuildLogBlock logBlock;
    private final Map<String, Waypoint> waypoints = new HashMap<>();
    private final Map<UUID, BossBar> waypointBars = new HashMap<>();

    public GuildTools(SectorPlugin plugin, GuildRegionListener protection) {
        this.plugin = plugin;
        this.protection = protection;
        guilds = plugin.getGuildManager();
        toolKey = new NamespacedKey(plugin, "guild_terrain_tool");
        sector = plugin.getConfig().getString("this-sector-name", "Sektor");
        logBlock = findLogBlock();
        Bukkit.getPluginManager().registerEvents(new GuildChestLocks(plugin), plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::refreshWaypoints, 10L, 10L);
        var mongo = plugin.getMongoDBManager();
        mongo.executeAsync(() -> mongo.getCollection(HISTORY_COLLECTION).createIndex(
                new Document("generation", 1).append("world", 1).append("x", 1).append("y", 1)
                        .append("z", 1).append("_id", -1))).exceptionally(error -> {
                    plugin.getLogger().warning("Could not index guild block history: " + error.getMessage());
                    return null;
                });
    }

    private GuildLogBlock findLogBlock() {
        var installed = Bukkit.getPluginManager().getPlugin("LogBlock");
        if (installed == null) return null;
        try {
            return new GuildLogBlock(installed);
        } catch (ReflectiveOperationException incompatible) {
            plugin.getLogger().warning("Unsupported LogBlock build: " + incompatible.getMessage());
            return null;
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void useTool(BlockPlaceEvent event) {
        var meta = event.getItemInHand().getItemMeta();
        String key = meta == null ? null : meta.getPersistentDataContainer().get(toolKey, PersistentDataType.STRING);
        if (key == null) return;
        final Tool tool;
        try { tool = Tool.valueOf(key); }
        catch (IllegalArgumentException invalid) { event.setCancelled(true); return; }
        Player player = event.getPlayer();
        Block block = event.getBlockPlaced();
        Guild guild = guilds.getGuildByMember(player.getUniqueId());
        if (!GuildRegionListener.contains(guild, block.getLocation())) {
            event.setCancelled(true);
            player.sendMessage(Messages.text("guild-panel.tool-own-territory", tool.label));
            return;
        }
        if (!guilds.allowsAt(player.getUniqueId(), block.getWorld().getName(), block.getX(), block.getZ(), tool.right)) {
            event.setCancelled(true);
            GuildRegionListener.deny(player);
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (event.isCancelled() || block.getType() != tool.item || plugin.isShutdownDraining()) return;
            Guild current = guilds.getGuildByMember(player.getUniqueId());
            if (!GuildRegionListener.contains(current, block.getLocation())
                    || !guilds.allowsAt(player.getUniqueId(), block.getWorld().getName(), block.getX(), block.getZ(), tool.right)) return;
            int changed = 0;
            block.setType(Material.AIR, false);
            for (int y = block.getY() - 1; y >= block.getWorld().getMinHeight(); y--) {
                Block target = block.getWorld().getBlockAt(block.getX(), y, block.getZ());
                if (target.getType() == Material.BEDROCK || target.getState() instanceof TileState
                        || plugin.getGeneratorManager().isGenerator(target.getLocation())) break;
                if (tool == Tool.FOSA) {
                    if (target.getType().isAir()) continue;
                    if (!protection.allowsBlock(player, target, target.getType(), false, false)) break;
                    target.setType(Material.AIR, false);
                } else {
                    if (!target.getType().isAir()) break;
                    Material material = tool == Tool.BOY ? Material.OBSIDIAN : Material.SAND;
                    if (!protection.allowsBlock(player, target, material, true, false)) break;
                    target.setType(material, false);
                }
                changed++;
            }
            player.sendMessage(Messages.text("guild-panel.tool-used", tool.label, changed));
            record(block, player, tool.label, changed + " bloków");
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void placed(BlockPlaceEvent event) {
        record(event.getBlockPlaced(), event.getPlayer(), "postawił", event.getBlockPlaced().getType().name());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void broken(BlockBreakEvent event) {
        record(event.getBlock(), event.getPlayer(), "zniszczył", event.getBlock().getType().name());
    }

    private void record(Block block, Player player, String action, String material) {
        var claims = guilds.getAllGuilds().stream().filter(guild -> GuildRegionListener.contains(guild, block.getLocation())).toList();
        for (Guild guild : claims) {
            plugin.getMongoDBManager().insertOneAsync(HISTORY_COLLECTION, new Document("generation", guild.getPersistenceGeneration())
                    .append("world", block.getWorld().getName()).append("x", block.getX()).append("y", block.getY())
                    .append("z", block.getZ()).append("player", player.getName()).append("action", action)
                    .append("material", material).append("at", new java.util.Date())).exceptionally(error -> {
                        plugin.getLogger().warning("Could not log guild block action: " + error.getMessage());
                        return null;
                    });
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        switch (command.getName()) {
            case "ppa" -> ping(player);
            case "ghistoria" -> history(player, args);
            case "guildtool" -> give(player, args);
            default -> { return false; }
        }
        return true;
    }

    private void ping(Player player) {
        Guild guild = guilds.getGuildByMember(player.getUniqueId());
        if (guild == null || guilds.permissionsRefreshing(guild.getTag()) || guilds.isPersistencePending(guild.getTag())
                || !guild.allows(player.getUniqueId(), GuildRank.Right.WAYPOINT)) {
            GuildRegionListener.deny(player);
            return;
        }
        Waypoint previous = waypoints.get(guild.getTag());
        long now = System.currentTimeMillis();
        if (previous != null && previous.expires() - now > WAYPOINT_MILLIS - 5000L) {
            player.sendMessage(Messages.text("guild-panel.waypoint-wait"));
            return;
        }
        var loc = player.getLocation();
        plugin.publishSectorNotice(ai.aisector.shared.net.SectorQuery.Kind.WAYPOINT, WAYPOINT_CHANNEL, String.join("|", guild.getTag(),
                guild.getPersistenceGeneration(), player.getUniqueId().toString(), GuildIncognito.chatIdentity(plugin, player),
                sector, loc.getWorld().getName(), Integer.toString(loc.getBlockX()), Integer.toString(loc.getBlockY()),
                Integer.toString(loc.getBlockZ()), Long.toString(now + WAYPOINT_MILLIS)))
                .exceptionally(error -> {
                    BukkitTaskScheduler.execute(plugin, () -> {
                        if (player.isOnline()) player.sendMessage(Messages.text("guild-panel.failed"));
                    });
                    return null;
                });
    }

    public void receiveWaypoint(String message) {
        String[] p = message.split("\\|", -1);
        if (p.length != 10 || !p[0].matches("[A-Z0-9]{2,5}") || !p[3].matches(GuildIncognito.CHAT_IDENTITY)
                || !p[4].matches("[A-Za-z0-9_-]{1,64}")) return;
        final Waypoint point;
        try {
            point = new Waypoint(p[1], UUID.fromString(p[2]), p[3], p[4], p[5], Integer.parseInt(p[6]),
                    Integer.parseInt(p[7]), Integer.parseInt(p[8]), Long.parseLong(p[9]));
        } catch (IllegalArgumentException invalid) { return; }
        BukkitTaskScheduler.execute(plugin, () -> {
            Guild guild = guilds.getGuild(p[0]);
            long remaining = point.expires() - System.currentTimeMillis();
            if (plugin.isShutdownDraining() || remaining <= 0 || remaining > WAYPOINT_MILLIS
                    || guild == null || !point.generation().equals(guild.getPersistenceGeneration())
                    || !guild.getMembers().contains(point.sender())) return;
            Waypoint old = waypoints.get(p[0]);
            if (old != null && old.expires() >= point.expires()) return;
            waypoints.put(p[0], point);
            for (Player member : Bukkit.getOnlinePlayers()) {
                if (!guild.getMembers().contains(member.getUniqueId())) continue;
                member.sendMessage(waypointText(member, guild, point).clickEvent(ClickEvent.copyToClipboard(
                        point.x() + " " + point.y() + " " + point.z())));
            }
        });
    }

    private Component waypointText(Player viewer, Guild guild, Waypoint point) {
        int sep = point.identity().indexOf('~');
        String name = sep < 0 ? point.identity() : GuildIncognito.mayReveal(plugin, viewer, point.sender(), guild.getTag())
                ? point.identity().substring(0, sep) : "[???] " + GuildIncognito.alias(point.sender());
        return LegacyComponentSerializer.legacySection().deserialize(Messages.text("guild-panel.waypoint",
                name, point.sector(), Integer.toString(point.x()), Integer.toString(point.y()), Integer.toString(point.z())));
    }

    private void refreshWaypoints() {
        long now = System.currentTimeMillis();
        waypoints.values().removeIf(point -> point.expires() <= now);
        waypointBars.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            Guild guild = plugin.isShutdownDraining() || waypoints.isEmpty() ? null : guilds.getGuildByMember(id);
            Waypoint point = guild == null ? null : waypoints.get(guild.getTag());
            if (point == null || !point.generation().equals(guild.getPersistenceGeneration())
                    || guilds.permissionsRefreshing(guild.getTag())) {
                BossBar bar = waypointBars.remove(id);
                if (bar != null) player.hideBossBar(bar);
                continue;
            }
            Component title = waypointText(player, guild, point);
            if (sector.equalsIgnoreCase(point.sector()) && player.getWorld().getName().equals(point.world())) {
                var location = player.getLocation();
                double dx = point.x() + .5 - location.getX(), dz = point.z() + .5 - location.getZ();
                double yaw = Math.toRadians(location.getYaw());
                double angle = Math.atan2(-dx, dz) - yaw;
                String arrow = Math.hypot(dx, dz) < 2 ? "●" : Math.cos(angle) > .85 ? "↑"
                        : Math.cos(angle) < -.85 ? "↓" : Math.sin(angle) < 0 ? "←" : "→";
                long distance = Math.round(Math.hypot(Math.hypot(dx, dz), point.y() - location.getY()));
                title = title.append(Component.text("  " + arrow + " " + distance + " m"));
            }
            BossBar bar = waypointBars.get(id);
            float progress = (point.expires() - now) / (float) WAYPOINT_MILLIS;
            if (bar == null) {
                bar = BossBar.bossBar(title, progress, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
                waypointBars.put(id, bar);
                player.showBossBar(bar);
            } else {
                bar.name(title);
                bar.progress(progress);
            }
        }
    }

    public void close() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            BossBar bar = waypointBars.get(player.getUniqueId());
            if (bar != null) player.hideBossBar(bar);
        }
        waypointBars.clear();
        waypoints.clear();
    }

    private void history(Player player, String[] args) {
        Block block = historyTarget(player, args);
        if (block == null) {
            player.sendMessage(Messages.text("guild-panel.history-target"));
            return;
        }
        Guild guild = guilds.getGuildByMember(player.getUniqueId());
        if (guild == null || !GuildRegionListener.contains(guild, block.getLocation())
                || !guilds.allowsAt(player.getUniqueId(), block.getWorld().getName(), block.getX(), block.getZ(), GuildRank.Right.LOGBLOCK)) {
            GuildRegionListener.deny(player);
            return;
        }
        var location = block.getLocation();
        try {
            if (logBlock != null && logBlock.available(location)) {
                java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        return logBlock.lookup(location);
                    } catch (ReflectiveOperationException error) {
                        throw new java.util.concurrent.CompletionException(error);
                    }
                }, task -> Bukkit.getScheduler().runTaskAsynchronously(plugin, task)).whenComplete((rows, error) ->
                        BukkitTaskScheduler.execute(plugin, () -> {
                            if (!canReadHistory(player, guild, block)) return;
                            if (error != null) {
                                plugin.getLogger().warning("LogBlock lookup failed: " + error.getMessage());
                                player.sendMessage(Messages.text("guild-panel.failed"));
                            } else if (rows.isEmpty()) player.sendMessage(Messages.text("guild-panel.history-empty"));
                            else for (var row : rows) player.sendMessage(Messages.text("guild-panel.history-sql",
                                        row.date(), row.player(), row.before(), row.after()));
                        }));
                return;
            }
        } catch (ReflectiveOperationException error) {
            plugin.getLogger().warning("LogBlock status check failed: " + error.getMessage());
        }
        var filter = Filters.and(Filters.eq("generation", guild.getPersistenceGeneration()), Filters.eq("world", block.getWorld().getName()),
                Filters.eq("x", block.getX()), Filters.eq("y", block.getY()), Filters.eq("z", block.getZ()));
        plugin.getMongoDBManager().executeAsync(() -> plugin.getMongoDBManager().getCollection(HISTORY_COLLECTION)
                .find(filter).sort(Sorts.descending("_id")).limit(8).maxTime(4, TimeUnit.SECONDS)
                .into(new java.util.ArrayList<>())).whenComplete((rows, error) -> BukkitTaskScheduler.execute(plugin, () -> {
            if (!canReadHistory(player, guild, block)) return;
            if (error != null || rows.isEmpty()) {
                player.sendMessage(Messages.text(error == null ? "guild-panel.history-empty" : "guild-panel.failed"));
                return;
            }
            for (Document row : rows) player.sendMessage(Messages.text("guild-panel.history", row.getDate("at"),
                    row.getString("player"), row.getString("action"), row.getString("material")));
        }));
    }

    private boolean canReadHistory(Player player, Guild guild, Block block) {
        Guild current = guilds.getGuildByMember(player.getUniqueId());
        return player.isOnline() && !plugin.isShutdownDraining() && current != null
                && java.util.Objects.equals(current.getPersistenceGeneration(), guild.getPersistenceGeneration())
                && GuildRegionListener.contains(current, block.getLocation())
                && guilds.allowsAt(player.getUniqueId(), block.getWorld().getName(), block.getX(), block.getZ(), GuildRank.Right.LOGBLOCK);
    }

    private Block historyTarget(Player player, String[] args) {
        if (args.length == 0) {
            var hit = player.rayTraceBlocks(6, FluidCollisionMode.NEVER);
            return hit == null ? null : hit.getHitBlock();
        }
        if (args.length != 3) return null;
        try {
            int x = Integer.parseInt(args[0]), y = Integer.parseInt(args[1]), z = Integer.parseInt(args[2]);
            var position = new org.bukkit.Location(player.getWorld(), x + .5, y + .5, z + .5);
            return y >= player.getWorld().getMinHeight() && y < player.getWorld().getMaxHeight()
                    && position.distanceSquared(player.getLocation()) <= 64 ? position.getBlock() : null;
        } catch (NumberFormatException invalid) { return null; }
    }

    private void give(Player player, String[] args) {
        if (!player.hasPermission("aisector.guild.tools") || args.length != 1) return;
        try {
            Tool tool = Tool.valueOf(args[0].toUpperCase(java.util.Locale.ROOT));
            player.getInventory().addItem(createToolItem(tool));
        } catch (IllegalArgumentException invalid) {
            player.sendMessage(Messages.text("guild-panel.tool-usage"));
        }
    }

    public List<ItemStack> createToolItems() {
        return Arrays.stream(Tool.values()).map(this::createToolItem).toList();
    }

    private ItemStack createToolItem(Tool tool) {
        ItemStack item = new ItemStack(tool.item);
        item.editMeta(meta -> {
            meta.displayName(Component.text(tool.label));
            meta.getPersistentDataContainer().set(toolKey, PersistentDataType.STRING, tool.name());
        });
        return item;
    }
}
