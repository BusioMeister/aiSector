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
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;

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
                            double x, double y, double z, float yaw, long expires, long updatedAt) {}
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
    private final Map<String, Long> waypointRemovals = new HashMap<>();
    private final Map<UUID, Map<UUID, BossBar>> waypointBars = new HashMap<>();
    private final Map<String, Map<UUID, TextDisplay>> waypointDisplays = new HashMap<>();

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
            for (int y = GuildToolPlacement.firstTargetY(block.getY());
                 y >= block.getWorld().getMinHeight(); y--) {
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
        if (!WaypointDisplayPolicy.isGameSector(sector)) {
            player.sendMessage(Messages.text("guild-panel.waypoint-only-game-sectors"));
            return;
        }
        Guild guild = guilds.getGuildByMember(player.getUniqueId());
        if (guild == null || guilds.permissionsRefreshing(guild.getTag()) || guilds.isPersistencePending(guild.getTag())
                || !guild.allows(player.getUniqueId(), GuildRank.Right.WAYPOINT)) {
            GuildRegionListener.deny(player);
            return;
        }
        Waypoint previous = waypoints.get(waypointKey(guild.getTag(), player.getUniqueId()));
        long now = System.currentTimeMillis();
        if (previous != null && previous.expires() - now > WAYPOINT_MILLIS - 5000L) {
            player.sendMessage(Messages.text("guild-panel.waypoint-wait"));
            return;
        }
        var loc = player.getLocation();
        Waypoint point = new Waypoint(guild.getPersistenceGeneration(), player.getUniqueId(),
                GuildIncognito.chatIdentity(plugin, player), sector, loc.getWorld().getName(),
                loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), now + WAYPOINT_MILLIS, now);
        publishWaypoint(guild.getTag(), point, player, true);
    }

    public void receiveWaypoint(String message) {
        String[] p = message.split("\\|", -1);
        if (p.length != 12 || !p[0].matches("[A-Z0-9]{2,5}") || !p[3].matches(GuildIncognito.CHAT_IDENTITY)
                || !p[4].matches("[A-Za-z0-9_-]{1,64}") || !p[5].matches("[A-Za-z0-9_-]{1,64}")) return;
        final Waypoint point;
        try {
            point = new Waypoint(p[1], UUID.fromString(p[2]), p[3], p[4], p[5], Double.parseDouble(p[6]),
                    Double.parseDouble(p[7]), Double.parseDouble(p[8]), Float.parseFloat(p[9]),
                    Long.parseLong(p[10]), Long.parseLong(p[11]));
        } catch (IllegalArgumentException invalid) { return; }
        if (!Double.isFinite(point.x()) || !Double.isFinite(point.y()) || !Double.isFinite(point.z())
                || !Float.isFinite(point.yaw())) return;
        BukkitTaskScheduler.execute(plugin, () -> {
            Guild guild = guilds.getGuild(p[0]);
            long remaining = point.expires() - System.currentTimeMillis();
            if (plugin.isShutdownDraining() || guild == null
                    || !point.generation().equals(guild.getPersistenceGeneration())
                    || !guild.getMembers().contains(point.sender())) return;
            String key = waypointKey(p[0], point.sender());
            Waypoint old = waypoints.get(key);
            if (point.expires() == 0L) {
                waypointRemovals.merge(key, point.updatedAt(), Math::max);
                if (old != null && point.updatedAt() > old.updatedAt()) {
                    removeWaypointLocally(key, point.sender());
                }
                return;
            }
            if (remaining <= 0 || remaining > WAYPOINT_MILLIS) return;
            Long removedAt = waypointRemovals.get(key);
            if (removedAt != null && removedAt >= point.updatedAt()) return;
            waypointRemovals.remove(key);
            if (old != null && old.expires() == point.expires() && old.updatedAt() >= point.updatedAt()) return;
            if (old != null && old.expires() > point.expires()) return;
            waypoints.put(key, point);
            if (old != null && old.expires() == point.expires()) return;
            for (Player member : Bukkit.getOnlinePlayers()) {
                if (!guild.getMembers().contains(member.getUniqueId())) continue;
                member.sendMessage(waypointText(member, guild, point).clickEvent(ClickEvent.copyToClipboard(
                        point.x() + " " + point.y() + " " + point.z())));
            }
        });
    }

    @EventHandler
    public void onWaypointDeath(PlayerDeathEvent event) {
        removeWaypointFor(event.getEntity());
    }

    @EventHandler
    public void onWaypointKick(PlayerKickEvent event) {
        if (!event.isCancelled()) removeWaypointFor(event.getPlayer());
    }

    @EventHandler
    public void onWaypointQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (plugin.getUserManager().isTransferPending(player)) return;
        removeWaypointFor(player);
    }

    private void removeWaypointFor(Player player) {
        Guild guild = guilds.getGuildByMember(player.getUniqueId());
        if (guild == null) return;
        String key = waypointKey(guild.getTag(), player.getUniqueId());
        Waypoint point = waypoints.get(key);
        if (point == null) return;
        removeWaypointLocally(key, player.getUniqueId());
        Waypoint tombstone = new Waypoint(point.generation(), point.sender(), point.identity(),
                point.sector(), point.world(), point.x(), point.y(), point.z(), point.yaw(), 0L,
                System.currentTimeMillis());
        publishWaypoint(guild.getTag(), tombstone, player, false);
    }

    private void removeWaypointLocally(String key, UUID sender) {
        waypoints.remove(key);
        waypointRemovals.merge(key, System.currentTimeMillis(), Math::max);
        Map<UUID, TextDisplay> displays = waypointDisplays.remove(key);
        if (displays != null) displays.values().forEach(TextDisplay::remove);
        waypointBars.forEach((viewerId, bars) -> {
            BossBar bar = bars.remove(sender);
            Player viewer = Bukkit.getPlayer(viewerId);
            if (bar != null && viewer != null) viewer.hideBossBar(bar);
        });
        waypointBars.entrySet().removeIf(entry -> entry.getValue().isEmpty());
    }

    private Component waypointText(Player viewer, Guild guild, Waypoint point) {
        String name = waypointName(viewer, guild, point);
        return LegacyComponentSerializer.legacySection().deserialize(Messages.text("guild-panel.waypoint",
                name, point.sector(), Integer.toString((int) Math.floor(point.x())),
                Integer.toString((int) Math.floor(point.y())), Integer.toString((int) Math.floor(point.z()))));
    }

    private String waypointName(Player viewer, Guild guild, Waypoint point) {
        int sep = point.identity().indexOf('~');
        return sep < 0 ? point.identity()
                : GuildIncognito.mayReveal(plugin, viewer, point.sender(), guild.getTag())
                ? point.identity().substring(0, sep) : "[???] " + GuildIncognito.alias(point.sender());
    }

    private static String waypointKey(String guildTag, UUID sender) {
        return guildTag + "/" + sender;
    }

    private void refreshWaypoints() {
        long now = System.currentTimeMillis();
        waypoints.values().removeIf(point -> point.expires() <= now);
        waypointRemovals.entrySet().removeIf(entry -> now - entry.getValue() > WAYPOINT_MILLIS);
        if (!WaypointDisplayPolicy.isGameSector(sector)) {
            waypointBars.forEach((viewerId, bars) -> {
                Player viewer = Bukkit.getPlayer(viewerId);
                if (viewer != null) bars.values().forEach(viewer::hideBossBar);
            });
            waypointBars.clear();
            waypointDisplays.values().forEach(displays ->
                    displays.values().forEach(TextDisplay::remove));
            waypointDisplays.clear();
            return;
        }
        waypointBars.entrySet().removeIf(entry -> {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null) return false;
            return true;
        });
        for (Map.Entry<String, Waypoint> entry : new java.util.ArrayList<>(waypoints.entrySet())) {
            Waypoint point = entry.getValue();
            Player sender = Bukkit.getPlayer(point.sender());
            if (sender == null) continue;
            var location = sender.getLocation();
            double dx = location.getX() - point.x(), dy = location.getY() - point.y(), dz = location.getZ() - point.z();
            float yawDelta = Math.abs(location.getYaw() - point.yaw());
            if (!sector.equalsIgnoreCase(point.sector()) || !location.getWorld().getName().equals(point.world())
                    || dx * dx + dy * dy + dz * dz > 0.04 || (yawDelta > 15 && yawDelta < 345)) {
                Waypoint update = new Waypoint(point.generation(), point.sender(),
                        GuildIncognito.chatIdentity(plugin, sender), sector, location.getWorld().getName(), location.getX(),
                        location.getY(), location.getZ(), location.getYaw(), point.expires(), now);
                waypoints.put(entry.getKey(), update);
                publishWaypoint(entry.getKey().substring(0, entry.getKey().indexOf('/')), update, sender, false);
            }
        }
        waypointDisplays.entrySet().removeIf(entry -> {
            Waypoint point = waypoints.get(entry.getKey());
            if (point != null) return false;
            entry.getValue().values().forEach(TextDisplay::remove);
            return true;
        });
        java.util.Set<UUID> activeSenders = new java.util.HashSet<>();
        java.util.Set<String> displaysRefreshed = new java.util.HashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            Guild guild = plugin.isShutdownDraining() || waypoints.isEmpty() ? null : guilds.getGuildByMember(id);
            if (guild == null || guilds.permissionsRefreshing(guild.getTag())) {
                Map<UUID, BossBar> bars = waypointBars.remove(id);
                if (bars != null) bars.values().forEach(player::hideBossBar);
                continue;
            }
            Map<UUID, BossBar> bars = waypointBars.computeIfAbsent(id, ignored -> new HashMap<>());
            java.util.Set<UUID> currentSenders = new java.util.HashSet<>();
            String prefix = guild.getTag() + "/";
            for (Map.Entry<String, Waypoint> entry : waypoints.entrySet()) {
                if (!entry.getKey().startsWith(prefix)) continue;
                Waypoint point = entry.getValue();
                if (!point.generation().equals(guild.getPersistenceGeneration())
                        || !guild.getMembers().contains(point.sender())) continue;
                activeSenders.add(point.sender());
                currentSenders.add(point.sender());
                if (displaysRefreshed.add(entry.getKey())) refreshWaypointDisplay(guild, point);
                Component title = waypointText(player, guild, point);
                if (player.getWorld().getName().equals(point.world())) {
                    var location = player.getLocation();
                    double dx = point.x() - location.getX(), dy = point.y() - location.getY(),
                            dz = point.z() - location.getZ();
                    double yaw = Math.toRadians(location.getYaw());
                    double angle = Math.atan2(-dx, dz) - yaw;
                    String arrow = Math.hypot(dx, dz) < 2 ? "●" : Math.cos(angle) > .85 ? "↑"
                            : Math.cos(angle) < -.85 ? "↓" : Math.sin(angle) < 0 ? "←" : "→";
                    long distance = Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
                    title = title.append(Component.text("  " + arrow + " " + distance + " m"));
                }
                BossBar bar = bars.get(point.sender());
                float progress = (point.expires() - now) / (float) WAYPOINT_MILLIS;
                if (bar == null) {
                    bar = BossBar.bossBar(title, progress, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
                    bars.put(point.sender(), bar);
                    player.showBossBar(bar);
                } else {
                    bar.name(title);
                    bar.progress(progress);
                }
            }
            bars.entrySet().removeIf(entry -> {
                if (currentSenders.contains(entry.getKey())) return false;
                player.hideBossBar(entry.getValue());
                return true;
            });
            if (bars.isEmpty()) {
                waypointBars.remove(id);
            }
        }
        waypointDisplays.entrySet().removeIf(entry -> {
            Waypoint point = waypoints.get(entry.getKey());
            if (point != null && activeSenders.contains(point.sender())) return false;
            entry.getValue().values().forEach(TextDisplay::remove);
            return true;
        });
    }

    private void refreshWaypointDisplay(Guild guild, Waypoint point) {
        Player sourcePlayer = Bukkit.getPlayer(point.sender());
        org.bukkit.World world = sourcePlayer == null ? Bukkit.getWorld(point.world()) : sourcePlayer.getWorld();
        String key = waypointKey(guild.getTag(), point.sender());
        Map<UUID, TextDisplay> displays = waypointDisplays.computeIfAbsent(key, ignored -> new HashMap<>());
        if (world == null) {
            displays.values().forEach(TextDisplay::remove);
            displays.clear();
            waypointDisplays.remove(key, displays);
            return;
        }
        double targetX = sourcePlayer == null ? point.x() : sourcePlayer.getLocation().getX();
        double targetY = sourcePlayer == null ? point.y() : sourcePlayer.getLocation().getY();
        double targetZ = sourcePlayer == null ? point.z() : sourcePlayer.getLocation().getZ();
        float targetYaw = sourcePlayer == null ? point.yaw() : sourcePlayer.getLocation().getYaw();
        double yaw = Math.toRadians(targetYaw);
        var target = new org.bukkit.Location(world, targetX, targetY, targetZ);
        boolean localTarget = sourcePlayer != null;
        java.util.Set<UUID> viewers = new java.util.HashSet<>();
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer.getWorld() != world || !guild.getMembers().contains(viewer.getUniqueId())) continue;
            UUID id = viewer.getUniqueId();
            viewers.add(id);
            var viewerLocation = viewer.getLocation();
            double distance = Math.sqrt(viewerLocation.distanceSquared(target));
            boolean directTarget = localTarget && distance <= 48.0;
            float scale = WaypointScalePolicy.scaleForDistance(distance) * (directTarget ? 1.5f : 1.0f);
            org.bukkit.Location displayLocation;
            if (directTarget) {
                displayLocation = new org.bukkit.Location(world, targetX + Math.sin(yaw) * .4,
                        targetY + 2.55, targetZ - Math.cos(yaw) * .4);
            } else {
                double dx = targetX - viewerLocation.getX(), dz = targetZ - viewerLocation.getZ();
                double horizontalDistance = Math.hypot(dx, dz);
                if (horizontalDistance < .01) {
                    dx = -Math.sin(Math.toRadians(viewerLocation.getYaw()));
                    dz = Math.cos(Math.toRadians(viewerLocation.getYaw()));
                    horizontalDistance = 1;
                }
                double markerDistance = 20.0;
                double sideOffset = (Math.floorMod(point.sender().hashCode(), 5) - 2) * 0.9;
                displayLocation = viewerLocation.clone().add(dx / horizontalDistance * markerDistance,
                        2.1, dz / horizontalDistance * markerDistance)
                        .add(-dz / horizontalDistance * sideOffset, 0, dx / horizontalDistance * sideOffset);
            }
            TextDisplay display = displays.get(id);
            if (display == null || !display.isValid() || display.getWorld() != world) {
                if (display != null) display.remove();
                display = world.spawn(displayLocation, TextDisplay.class, entity -> {
                    entity.setBillboard(Display.Billboard.CENTER);
                    entity.setDefaultBackground(false);
                    entity.setSeeThrough(true);
                    entity.setShadowed(true);
                    entity.setViewRange(8.0f);
                    entity.setTeleportDuration(2);
                    entity.setVisibleByDefault(false);
                    entity.setPersistent(false);
                });
                displays.put(id, display);
            } else {
                display.teleport(displayLocation);
            }
            String name = waypointName(viewer, guild, point);
            display.text(LegacyComponentSerializer.legacySection().deserialize(localTarget
                    ? Messages.text("guild-panel.waypoint-hologram", name, Math.round(distance))
                    : Messages.text("guild-panel.waypoint-hologram-remote",
                            point.sector(), name, Math.round(distance))));
            display.setTransformation(new Transformation(new Vector3f(), new Quaternionf(),
                    new Vector3f(scale, scale, scale), new Quaternionf()));
            viewer.showEntity(plugin, display);
        }
        displays.entrySet().removeIf(entry -> {
            if (viewers.contains(entry.getKey())) return false;
            entry.getValue().remove();
            return true;
        });
        if (displays.isEmpty()) {
            waypointDisplays.remove(key, displays);
        }
    }

    private void publishWaypoint(String tag, Waypoint point, Player player, boolean reportFailure) {
        String message = String.join("|", tag, point.generation(), point.sender().toString(), point.identity(),
                point.sector(), point.world(), Double.toString(point.x()), Double.toString(point.y()),
                Double.toString(point.z()), Float.toString(point.yaw()), Long.toString(point.expires()),
                Long.toString(point.updatedAt()));
        plugin.publishSectorNotice(ai.aisector.shared.net.SectorQuery.Kind.WAYPOINT, message)
                .exceptionally(error -> {
                    if (reportFailure) BukkitTaskScheduler.execute(plugin, () -> {
                        if (player.isOnline()) player.sendMessage(Messages.text("guild-panel.failed"));
                    });
                    return null;
                });
    }

    public void close() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            Map<UUID, BossBar> bars = waypointBars.get(player.getUniqueId());
            if (bars != null) bars.values().forEach(player::hideBossBar);
        }
        waypointBars.clear();
        waypoints.clear();
        waypointRemovals.clear();
        waypointDisplays.values().forEach(displays -> displays.values().forEach(TextDisplay::remove));
        waypointDisplays.clear();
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
