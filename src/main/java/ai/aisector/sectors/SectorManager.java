package ai.aisector.sectors;

import ai.aisector.SectorPlugin;
import ai.aisector.database.RedisManager;
import ai.aisector.shared.RedisChannels;
import ai.aisector.shared.database.SectorTransfers;
import ai.aisector.shared.net.SectorQuery;
import ai.aisector.shared.net.SectorTransferRequest;
import ai.aisector.utils.BukkitTaskScheduler;
import org.bukkit.Bukkit;

import ai.aisector.utils.Messages;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.util.*;
import java.util.concurrent.CompletableFuture;

public class SectorManager {
    private static final int MAX_TRANSFER_KEYS = 4;
    private static final int MAX_TRANSFER_VALUE_CHARS = 2_097_152;
    private static final String PUBLISH_TRANSFER_SCRIPT = "local count = tonumber(ARGV[1]); "
            + "local ttl = tonumber(ARGV[2]); "
            + "if redis.call('exists', KEYS[count + 1]) ~= 0 then return -1; end; "
            + "for i = count + 2, count + 5, 2 do "
            + "if redis.call('exists', KEYS[i]) ~= 0 and redis.call('exists', KEYS[i + 1]) ~= 0 "
            + "then return -1 end; end; "
             + "for i = 1, count do redis.call('setex', KEYS[i], ttl, ARGV[i + 2]); end; "
             + "redis.call('setex', KEYS[count + 1], ttl, ARGV[count + 5]); "
             + "if ARGV[count + 6] == 'netty' then return 1; end; "
            + "local subscribers = redis.call('publish', ARGV[count + 3], ARGV[count + 4]); "
            + "if subscribers == 0 then redis.call('del', KEYS[count + 1]); "
            + "for i = 1, count do "
            + "if redis.call('get', KEYS[i]) == ARGV[i + 2] then redis.call('del', KEYS[i]); end; "
             + "end; end; return subscribers";
    private static final String CANCEL_PENDING_NETTY_TRANSFER =
            "local raw = redis.call('get', KEYS[1]); if not raw then return 0 end; "
            + "local t = cjson.decode(raw); "
            + "if t.id ~= ARGV[1] or t.state ~= 'pending' or t.transport ~= 'netty' then return 0 end; "
            + "for key, value in pairs(t.entries) do "
            + "if redis.call('get', key) == value then redis.call('del', key); end; end; "
            + "return redis.call('del', KEYS[1]);";

    private final SectorPlugin plugin;
    private final RedisManager redisManager;
    private final Map<String, Sector> sectors = new HashMap<>();
    private SpawnLayout spawnLayout;
    private SeamChunkWarmer seamChunkWarmer;

    public SectorManager(SectorPlugin plugin, RedisManager redisManager) {
        this.plugin = plugin;
        this.redisManager = redisManager;
        loadSectorsFromFile();
    }
    public void loadSectorsFromFile() {
        File file = new File(plugin.getDataFolder(), "sectors.yml");
        if (!file.exists()) {
            try {
                plugin.saveResource("sectors.yml", false);
            } catch (Exception e) {
                plugin.getLogger().severe("Could not create sectors.yml: " + e.getMessage());
                return;
            }
        }

        YamlConfiguration config = YamlConfiguration.loadConfiguration(file);
        ConfigurationSection sectorSection = config.getConfigurationSection("sectors");
        if (sectorSection == null) {
            plugin.getLogger().warning("No 'sectors' section found in " + file.getPath());
            return;
        }

        Map<String, Sector> candidate = new HashMap<>();
        boolean malformed = false;
        for (String key : sectorSection.getKeys(false)) {
            ConfigurationSection s = sectorSection.getConfigurationSection(key);
            if (s == null) {
                plugin.getLogger().severe("Invalid sector definition '" + key + "': expected a section.");
                malformed = true;
                continue;
            }
            Integer minX = strictCoordinate(s, "minX");
            Integer maxX = strictCoordinate(s, "maxX");
            Integer minZ = strictCoordinate(s, "minZ");
            Integer maxZ = strictCoordinate(s, "maxZ");
            if (minX == null || maxX == null || minZ == null || maxZ == null) {
                plugin.getLogger().severe("Invalid integer bounds in sector definition '" + key + "'.");
                malformed = true;
                continue;
            }
            String normalizedName = normalizeSectorName(key);
            if (candidate.putIfAbsent(normalizedName, new Sector(key, minX, maxX, minZ, maxZ)) != null) {
                plugin.getLogger().severe("Duplicate sector name ignoring case: '" + key + "'.");
                malformed = true;
            }
        }
        String validationError = SectorDefinitionValidation.validate(candidate.values());
        if (malformed || validationError != null || candidate.isEmpty()) {
            plugin.getLogger().severe("Sector configuration rejected without partial registration: "
                    + (validationError == null ? "malformed or empty definition" : validationError));
            return;
        }
        SpawnLayout candidateLayout = null;
        if (config.contains("locked-spawn")) {
            try {
                ConfigurationSection spawn = config.getConfigurationSection("locked-spawn");
                if (spawn == null) throw new IllegalArgumentException("Expected locked-spawn section");
                candidateLayout = SpawnLayout.create(candidate, spawn.getString("sector"),
                        spawn.getString("spawn-world"), spawn.getString("game-world"), spawn.getStringList("game-sectors"));
            } catch (IllegalArgumentException invalid) {
                plugin.getLogger().severe("Locked spawn configuration rejected: " + invalid.getMessage());
                return;
            }
        }
        sectors.clear();
        sectors.putAll(candidate);
        spawnLayout = candidateLayout;
        plugin.getLogger().info("Załadowano sektory: " + sectors.size());
    }

    private Integer strictCoordinate(ConfigurationSection section, String key) {
        Object raw = section.get(key);
        if (!(raw instanceof Number number)) return null;
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value != Math.rint(value)
                || value < -30_000_000 || value > 30_000_000) return null;
        return (int) value;
    }


    // Wyszukiwanie jest teraz bardziej wydajne dzięki pętli po wartościach mapy
    public String getSectorForLocation(int x, int z) {
        for (Sector s : sectors.values()) {
            if (s.isInside(x, z)) return s.getName();
        }
        return "";
    }

    public Sector getSector(int x, int z) {
        for (Sector s : sectors.values()) {
            if (s.isInside(x, z)) return s;
        }
        return null;
    }

    // Ta metoda jest teraz natychmiastowa dzięki użyciu Mapy
    public Sector getSectorByName(String name) {
        String key = normalizeSectorName(name);
        return key == null ? null : sectors.get(key);
    }

    public boolean isLockedSpawnBackend() {
        return spawnLayout != null && isLocalSector(spawnLayout.spawn());
    }

    public void warmGameSeam() {
        if (spawnLayout == null || spawnLayout.game().stream().noneMatch(this::isLocalSector)) return;
        World world = Bukkit.getWorld(spawnLayout.gameWorld());
        if (world == null) {
            plugin.getLogger().warning("Cannot warm sector seam: game world is not loaded");
            return;
        }
        try {
            List<SeamChunkPlan> chunks = SeamChunkPlan.between(spawnLayout.game().getFirst(), spawnLayout.game().getLast());
            stopWarmingGameSeam();
            seamChunkWarmer = new SeamChunkWarmer(plugin, world, chunks);
            seamChunkWarmer.start();
        } catch (IllegalArgumentException invalid) {
            plugin.getLogger().warning("Cannot warm sector seam: " + invalid.getMessage());
        }
    }

    public void stopWarmingGameSeam() {
        if (seamChunkWarmer != null) {
            seamChunkWarmer.close();
            seamChunkWarmer = null;
        }
    }

    public boolean owns(Location location) {
        Sector sector = getSectorAt(location);
        return sector != null && isLocalSector(sector);
    }

    public Sector getSectorAt(Location location) {
        if (!isSectorWorld(location)) return null;
        return getSector(location.getBlockX(), location.getBlockZ());
    }

    public Sector localSectorAtWorld(Location location) {
        if (!isSectorWorld(location)) return null;
        return getSectorByName(plugin.getConfig().getString("this-sector-name", ""));
    }

    private boolean isSectorWorld(Location location) {
        if (spawnLayout != null) {
            String world = isLockedSpawnBackend() ? spawnLayout.spawnWorld() : spawnLayout.gameWorld();
            return world.equals(location.getWorld().getName());
        }
        return true;
    }

    boolean isLocalSector(Sector sector) {
        return sector.getName().equalsIgnoreCase(plugin.getConfig().getString("this-sector-name", ""));
    }

    public boolean insideLockedSpawn(Location location) {
        return isLockedSpawnBackend() && location.getWorld().getName().equals(spawnLayout.spawnWorld())
                && spawnLayout.spawn().isInside(location.getBlockX(), location.getBlockZ());
    }

    public Location lockedSpawnLocation() {
        World world = Bukkit.getWorld(spawnLayout.spawnWorld());
        if (world == null) throw new IllegalStateException("Locked spawn world is unavailable");
        Location spawn = world.getSpawnLocation();
        if (!insideLockedSpawn(spawn)) throw new IllegalStateException("World spawn must be inside the locked spawn sector");
        return spawn;
    }

    private record RandomExit(String sector, String targetJson) { }

    private RandomExit chooseSpawnExit() {
        var random = java.util.concurrent.ThreadLocalRandom.current();
        Sector sector = spawnLayout.choose(random);
        return new RandomExit(sector.getName(), new org.bson.Document("world", spawnLayout.gameWorld())
                .append("x", SpawnLayout.coordinate(random, sector.getMinX(), sector.getMaxX()) + 0.5)
                .append("z", SpawnLayout.coordinate(random, sector.getMinZ(), sector.getMaxZ()) + 0.5)
                .append("surface", true).toJson());
    }

    public Sector randomArrivalSector(Location location) {
        if (spawnLayout == null || !location.getWorld().getName().equals(spawnLayout.gameWorld())) return null;
        Sector local = getSector(location.getBlockX(), location.getBlockZ());
        return local != null && spawnLayout.game().contains(local) && isLocalSector(local) ? local : null;
    }

    public Location recoveryLandingSeed(Location location) {
        if (spawnLayout == null || isLockedSpawnBackend() || randomArrivalSector(location) != null) return null;
        World world = Bukkit.getWorld(spawnLayout.gameWorld());
        if (world == null) throw new IllegalStateException("Game world is unavailable");
        Sector local = spawnLayout.game().stream().filter(this::isLocalSector).findFirst().orElseThrow();
        var random = java.util.concurrent.ThreadLocalRandom.current();
        return new Location(world, SpawnLayout.coordinate(random, local.getMinX(), local.getMaxX()) + .5,
                0, SpawnLayout.coordinate(random, local.getMinZ(), local.getMaxZ()) + .5);
    }

    CompletableFuture<Void> transferFromSpawnButton(Player player) {
        if (!insideLockedSpawn(player.getLocation()))
            return CompletableFuture.failedFuture(new IllegalStateException("Player is not on locked spawn"));
        var exit = chooseSpawnExit();
        var snapshot = plugin.getUserManager().serializePlayerDataForTransfer(player, player.getLocation());
        if (plugin.getDurableSeams() != null)
            return transferDurable(player, exit.sector(), snapshot, null, exit.targetJson(), "spawn-button", null);
        return transferPlayerAsync(player, exit.sector(), snapshot,
                 Map.of("player:final_teleport_target:" + player.getUniqueId(), exit.targetJson()), 60, "spawn-button", null);
    }

    public CompletableFuture<Void> returnAfterFailedRandomArrival(Player player, Sector failedSector) {
        if (spawnLayout == null || !spawnLayout.game().contains(failedSector) || !isLocalSector(failedSector))
            return CompletableFuture.failedFuture(new IllegalStateException("Not a locked-spawn game backend"));
        Location position = player.getLocation();
        String snapshot = plugin.getUserManager().serializePlayerDataForTransfer(player, position);
        // Overwrite the old random target atomically with the back-transfer. Spawn resolves
        // its own configured world spawn, so the source need not load that world's terrain.
        Sector spawn = spawnLayout.spawn();
        String target = new org.bson.Document("world", spawnLayout.spawnWorld())
                .append("x", spawn.getMinX() + .5).append("y", 0).append("z", spawn.getMinZ() + .5).toJson();
        return transferPlayerAsync(player, spawn.getName(), snapshot,
                Map.of("player:final_teleport_target:" + player.getUniqueId(), target));
    }

    /** Stores a captured player snapshot off-thread, then requests the proxy transfer. */
    public CompletableFuture<Void> transferPlayerAsync(Player player, String sectorId, String playerData) {
        return transferPlayerAsync(player, sectorId, playerData, Collections.emptyMap());
    }

    public CompletableFuture<Void> transferAcrossSeam(Player player, Sector destination, Location arrival,
                                                       String playerData, org.bukkit.event.player.PlayerMoveEvent move) {
        String target = new org.bson.Document("world", arrival.getWorld().getName())
                .append("x", arrival.getX()).append("y", arrival.getY()).append("z", arrival.getZ())
                .append("yaw", arrival.getYaw()).append("pitch", arrival.getPitch())
                 .append("seam", destination.getName()).toJson();
        if (plugin.getDurableSeams() != null) {
            return transferDurable(player, destination.getName(), playerData, move, target, "-", null);
        }
        return transferPlayerAsync(player, destination.getName(), playerData,
                 Map.of("player:final_teleport_target:" + player.getUniqueId(), target), 60, null, move);
    }

    public CompletableFuture<Void> transferAfterRespawn(Player player, String destination, String snapshot,
                                                        Map<String, String> transferKeys) {
        String source = plugin.getConfig().getString("this-sector-name", "");
        if (plugin.getDurableSeams() == null
                || !SectorTransferRequest.isRespawnRoute(source, destination, SectorTransferRequest.RESPAWN))
            return transferPlayerAsync(player, destination, snapshot, transferKeys);
        UUID uuid = player.getUniqueId();
        return transferDurable(player, destination, snapshot, null, transferKeys.get("player:final_teleport_target:" + uuid),
                SectorTransferRequest.RESPAWN, transferKeys.get("player:is_respawning:" + uuid));
    }

    private CompletableFuture<Void> transferDurable(Player player, String destination, String snapshot,
                                                    org.bukkit.event.player.PlayerMoveEvent move, String target,
                                                    String kind, String respawnMarker) {
        var transfers = plugin.getDurableSeams();
        String source = plugin.getConfig().getString("this-sector-name", "");
        if (isLockedSpawnBackend() != SectorTransferRequest.isSpawnExit(kind)
                || !SectorTransferRequest.isDurableRoute(source, destination, kind)
                || snapshot == null || snapshot.isEmpty() || target == null
                || (SectorTransferRequest.RESPAWN.equals(kind) != (respawnMarker != null)))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid durable transfer"));
        var payload = new SectorTransfers.Payload(snapshot, target, respawnMarker);
        var request = new SectorTransferRequest(player.getUniqueId(), destination, kind, UUID.randomUUID());
        var dispatch = plugin.getUserManager().prepareTransferProfileAsync(player, move, request.operation())
                .thenCompose(ignored -> plugin.querySector(SectorQuery.Kind.TRANSFER_SESSION, request.player().toString())
                        .thenApply(UUID::fromString)
                        .exceptionallyCompose(error -> {
                            releaseDurableSource(player, request.operation());
                            return CompletableFuture.failedFuture(error);
                        }))
                .thenCompose(session -> {
                    var route = new SectorTransfers.Route(request.player(), request.operation(), session, source,
                            request.destination(), request.exit());
                    return stageDurableSeam(transfers, route, payload).thenCompose(staged -> {
                        if (!staged) {
                            releaseDurableSource(player, route.operation());
                            return CompletableFuture.<Void>failedFuture(new IllegalStateException("Previous seam is unresolved"));
                        }
                        if (!plugin.getUserManager().isTransferPending(player))
                            return CompletableFuture.<Void>failedFuture(new IllegalStateException("Seam source disconnected"));
                        return plugin.querySector(SectorQuery.Kind.DURABLE_SEAM, request.encode()).<Void>thenApply(reply -> {
                            if (!"dispatched".equals(reply)) throw new IllegalStateException("Proxy rejected the durable seam");
                            return null;
                        });
                    }).exceptionallyCompose(error -> transfers.cancelPrepared(route)
                            .thenCompose(cancelled -> cancelled ? CompletableFuture.completedFuture(true)
                                    : transfers.read(route.player()).thenApply(current -> current == null
                                            || (current.route().operation().equals(route.operation())
                                            && current.phase() == SectorTransfers.Phase.CANCELLED)))
                            .whenComplete((unrouted, cleanupError) -> {
                                if (Boolean.TRUE.equals(unrouted)) releaseDurableSource(player, route.operation());
                                if (cleanupError != null) plugin.getLogger().warning("Unresolved seam " + route.operation()
                                        + ": " + cleanupError.getMessage());
                            }).thenCompose(ignored -> CompletableFuture.failedFuture(error)));
                });
        dispatch.whenComplete((ignored, error) -> {
            if (error == null) return;
            plugin.getLogger().warning("Could not dispatch durable seam " + request.operation() + " for "
                    + request.player() + ": " + error.getMessage());
            BukkitTaskScheduler.execute(plugin, () -> {
                if (Bukkit.getPlayer(request.player()) == player && player.isOnline())
                    player.sendMessage(Messages.text("sector-manager.transfer-nie-powiodl-sie-jesli-polaczenie-nie"));
            });
        });
        return dispatch;
    }

    private CompletableFuture<Boolean> stageDurableSeam(SectorTransfers transfers, SectorTransfers.Route route,
                                                        SectorTransfers.Payload payload) {
        return transfers.read(route.player()).thenCompose(previous -> {
            if (previous == null || !previous.active())
                return transfers.prepare(route, previous == null ? null : previous.route().operation(), payload);
            if (previous.phase() == SectorTransfers.Phase.PREPARED
                    && !previous.route().sourceSession().equals(route.sourceSession())) {
                return transfers.cancelPrepared(previous.route()).thenCompose(cancelled ->
                        cancelled ? transfers.prepare(route, previous.route().operation(), payload)
                                : CompletableFuture.completedFuture(false));
            }
            return CompletableFuture.completedFuture(false);
        });
    }

    private void releaseDurableSource(Player player, UUID operation) {
        BukkitTaskScheduler.execute(plugin, () -> plugin.getUserManager().abortSectorTransfer(player, operation));
    }

    public void acceptDurableAdminSave(String message) {
        var request = SectorTransferRequest.parse(message);
        var transfers = plugin.getDurableSeams();
        if (transfers == null || !SectorTransferRequest.isAdminKind(request.exit())) return;
        transfers.read(request.player()).thenAccept(transfer -> {
            if (transfer == null || transfer.phase() != SectorTransfers.Phase.PREPARED || transfer.payload() == null
                    || transfer.payload().snapshot() != null) return;
            var route = transfer.route();
            if (!route.operation().equals(request.operation()) || !route.destination().equals(request.destination())
                    || !route.exit().equals(request.exit())
                    || !route.source().equals(plugin.getConfig().getString("this-sector-name", ""))) return;
            BukkitTaskScheduler.execute(plugin, () -> saveDurableAdminTransfer(transfers, request, route, transfer.payload().target()));
        }).exceptionally(error -> {
            plugin.getLogger().warning("Could not read administrative transfer " + request.operation() + ": " + error.getMessage());
            return null;
        });
    }

    private void saveDurableAdminTransfer(SectorTransfers transfers, SectorTransferRequest request, SectorTransfers.Route route,
                                          String target) {
        Player player = Bukkit.getPlayer(route.player());
        var users = plugin.getUserManager();
        if (player == null || !player.isOnline() || users.isArriving(player) || users.isTransferPending(player)
                || (isLockedSpawnBackend() && !SectorTransferRequest.ADMIN_SUMMON.equals(route.exit())
                && !(SectorTransferRequest.ADMIN_TP.equals(route.exit()) && player.isOp()))) return;

        final String snapshot;
        try {
            snapshot = users.serializePlayerDataForTransfer(player, player.getLocation());
        } catch (RuntimeException error) {
            plugin.getLogger().warning("Could not take administrative transfer snapshot " + route.operation() + ": " + error.getMessage());
            return;
        }
        users.prepareTransferProfileAsync(player, null, route.operation())
                .thenCompose(ignored -> transfers.attachAdminSnapshot(route, snapshot, target))
                .thenCompose(saved -> {
                    if (!saved || !users.isTransferPending(player))
                        return CompletableFuture.failedFuture(new IllegalStateException("Administrative transfer is no longer pending"));
                    return plugin.querySector(SectorQuery.Kind.DURABLE_SEAM, request.encode());
                })
                .thenAccept(reply -> {
                    if (!"dispatched".equals(reply)) throw new IllegalStateException("Proxy refused the administrative transfer");
                })
                .whenComplete((ignored, error) -> {
                    if (error == null) return;
                    plugin.getLogger().warning("Could not dispatch administrative transfer " + route.operation() + ": " + error.getMessage());
                    transfers.cancelPrepared(route).thenCompose(cancelled -> cancelled ? CompletableFuture.completedFuture(true)
                            : transfers.read(route.player()).thenApply(current -> current == null
                                    || (current.route().operation().equals(route.operation())
                                    && current.phase() == SectorTransfers.Phase.CANCELLED)))
                            .thenAccept(released -> {
                                if (released) releaseDurableSource(player, route.operation());
                            }).exceptionally(cleanupError -> {
                                plugin.getLogger().warning("Unresolved administrative transfer " + route.operation()
                                        + ": " + cleanupError.getMessage());
                                return null;
                            });
                });
    }

    public CompletableFuture<Void> transferPlayerAsync(Player player, String sectorId, String playerData,
                                                       Map<String, String> transferKeys) {
        return transferPlayerAsync(player, sectorId, playerData, transferKeys, 60);
    }

    public CompletableFuture<Void> transferToCoordinates(Player player, String destination, String snapshot, String target) {
        String source = plugin.getConfig().getString("this-sector-name", "");
        if (plugin.getDurableSeams() != null && !isLockedSpawnBackend()
                && SectorTransferRequest.isDurableWarmup(source, destination, SectorTransferRequest.WARMUP))
            return transferDurable(player, destination, snapshot, null, target, SectorTransferRequest.WARMUP, null);
        return transferPlayerAsync(player, destination, snapshot, Map.of("player:final_teleport_target:" + player.getUniqueId(), target));
    }

    public CompletableFuture<Void> transferPlayerAsync(Player player, String sectorId, String playerData,
                                                       Map<String, String> transferKeys, int ttlSeconds) {
        return transferPlayerAsync(player, sectorId, playerData, transferKeys, ttlSeconds, null, null);
    }

    /** Called only after a home, guild-home or accepted TPA route completes its warmup. */
    public CompletableFuture<Void> transferAfterTeleportWarmup(Player player, String sectorId, String playerData,
                                                               String key, String target, int ttlSeconds) {
        String spawnExit = null;
        if (isLockedSpawnBackend()) {
            var location = org.bson.Document.parse(target);
            if (!key.equals("player:final_teleport_target:" + player.getUniqueId())
                    || !isValidSpawnWarmupTarget(sectorId, location)
                    || !insideLockedSpawn(player.getLocation())) {
                player.sendMessage(Messages.text("sector-manager.cel-teleportacji-nie-nalezy-do-sektora-gry"));
                return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid Spawn warmup target"));
            }
            spawnExit = "spawn-warmup";
        }
        String source = plugin.getConfig().getString("this-sector-name", "");
        String route = spawnExit == null ? SectorTransferRequest.WARMUP : spawnExit;
        if (plugin.getDurableSeams() != null && SectorTransferRequest.isDurableWarmup(source, sectorId, route))
            return transferDurable(player, sectorId, playerData, null, target, route, null);
        return transferPlayerAsync(player, sectorId, playerData, Map.of(key, target), ttlSeconds, spawnExit, null);
    }

    private boolean isValidSpawnWarmupTarget(String sectorId, org.bson.Document location) {
        if (sectorId == null || !spawnLayout.gameWorld().equals(location.get("world"))) return false;
        if (!(location.get("x") instanceof Number x) || !(location.get("y") instanceof Number y)
                || !(location.get("z") instanceof Number z) || !Double.isFinite(x.doubleValue())
                || !Double.isFinite(y.doubleValue()) || !Double.isFinite(z.doubleValue())) return false;
        return spawnLayout.game().stream().anyMatch(sector -> sector.getName().equalsIgnoreCase(sectorId)
                && sector.isInside((int) Math.floor(x.doubleValue()), (int) Math.floor(z.doubleValue())));
    }

    private CompletableFuture<Void> transferPlayerAsync(Player player, String sectorId, String playerData,
                                                         Map<String, String> transferKeys, int ttlSeconds, String spawnExit,
                                                         org.bukkit.event.player.PlayerMoveEvent initialSeamMove) {
        Objects.requireNonNull(player, "player");
        if (isLockedSpawnBackend() && spawnExit == null) {
            player.sendMessage(Messages.text("sector-manager.uzyj-przycisku-domu-bazy-gildii-albo-zaakceptowanego"));
            return CompletableFuture.failedFuture(new IllegalStateException("Missing authorized Spawn exit route"));
        }
        if (redisManager == null)
            return CompletableFuture.failedFuture(new IllegalStateException("This legacy route is unavailable without Redis"));
        if (sectorId == null || !sectorId.matches("[A-Za-z0-9_-]{1,64}")) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid sector name"));
        }
        Objects.requireNonNull(transferKeys, "transferKeys");
        if (ttlSeconds <= 0) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Transfer TTL must be positive"));
        }

        UUID playerUuid = player.getUniqueId();
        if (transferKeys.size() > MAX_TRANSFER_KEYS
                || (playerData != null && playerData.length() > MAX_TRANSFER_VALUE_CHARS)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Transfer payload exceeds limits"));
        }
        for (Map.Entry<String, String> entry : transferKeys.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || value == null || value.length() > MAX_TRANSFER_VALUE_CHARS
                    || !isAllowedTransferKey(playerUuid, key)) {
                return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid transfer metadata"));
            }
        }
        if ((long) (playerData == null ? 0 : playerData.length())
                + transferKeys.values().stream().mapToLong(String::length).sum()
                > MAX_TRANSFER_VALUE_CHARS) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Total transfer payload exceeds limit"));
        }
        String playerName = player.getName();
        String sourceSector = plugin.getConfig().getString("this-sector-name", "");
        UUID transferId = UUID.randomUUID();
        var request = new SectorTransferRequest(playerUuid, sectorId, spawnExit == null ? "-" : spawnExit, transferId);
        boolean netty = plugin.usesNettyForSectorData();
        String transferKey = "player:sector_transfer:" + playerUuid;
        String transport = netty ? "netty" : "redis";
        Map<String, String> keysToWrite = new HashMap<>(transferKeys);
        CompletableFuture<Void> result = plugin.getUserManager().prepareTransferProfileAsync(player, initialSeamMove, transferId)
                 .thenCompose(saved -> redisManager.executeAsync(jedis -> {
            List<String> keys = new ArrayList<>();
            List<String> arguments = new ArrayList<>();
            if (playerData != null) {
                keys.add("player:data:" + playerUuid);
                arguments.add(playerData);
            }
            keysToWrite.forEach((key, value) -> {
                keys.add(key);
                arguments.add(value);
            });
            arguments.add(0, Integer.toString(keys.size()));
            arguments.add(1, Integer.toString(ttlSeconds));
            arguments.add(RedisChannels.SECTOR_TRANSFER);
             arguments.add(request.encode());
            Map<String, String> snapshotKeys = new HashMap<>(keysToWrite);
            if (playerData != null) snapshotKeys.put("player:data:" + playerUuid, playerData);
             arguments.add(new org.bson.Document("id", transferId.toString()).append("source", sourceSector)
                     .append("destination", sectorId).append("exit", request.exit()).append("transport", transport)
                     .append("state", "pending").append("entries", snapshotKeys).toJson());
             arguments.add(transport);
             keys.add(transferKey);
            for (String target : List.of("player:final_teleport_target:", "player:force_sector_spawn:")) {
                keys.add(target + playerUuid);
                keys.add(target + playerUuid + ":request");
            }
            return ((Number) jedis.eval(PUBLISH_TRANSFER_SCRIPT, keys, arguments)).longValue();
         })).thenCompose(staged -> {
             if (staged > 0) {
                 return netty ? dispatchNettyTransfer(player, request, transferKey) : CompletableFuture.completedFuture(null);
             }
             BukkitTaskScheduler.execute(plugin, () -> plugin.getUserManager().abortSectorTransfer(player, transferId));
             return CompletableFuture.failedFuture(new IllegalStateException(staged == 0
                    ? "No proxy is subscribed to sector transfers" : "Previous sector transfer is still active"));
        });

        result.whenComplete((ignored, error) -> {
            if (error == null) return;
            boolean scheduled = BukkitTaskScheduler.execute(plugin, () -> {
                plugin.getLogger().warning("Could not transfer " + playerName + " to " + sectorId
                        + ": " + error.getMessage());
                if (player.isOnline() && Bukkit.getPlayer(playerUuid) == player) {
                    player.sendMessage(Messages.text("sector-manager.transfer-nie-powiodl-sie-jesli-polaczenie-nie"));
                }
            });
            if (!scheduled) {
                plugin.getLogger().warning("Transfer failed during shutdown for " + playerUuid);
            }
        });
         return result;
     }

    private CompletableFuture<Void> dispatchNettyTransfer(Player player, SectorTransferRequest request, String transferKey) {
        return plugin.querySector(SectorQuery.Kind.SECTOR_TRANSFER, request.encode()).<Void>thenApply(reply -> {
            if (!"dispatched".equals(reply)) throw new IllegalStateException("Proxy rejected the staged sector transfer");
            return null;
        }).exceptionallyCompose(error -> redisManager.executeAsync(jedis ->
                ((Number) jedis.eval(CANCEL_PENDING_NETTY_TRANSFER, List.of(transferKey),
                        List.of(request.operation().toString()))).longValue())
                .handle((removed, rollbackError) -> {
                    if (rollbackError != null) {
                        plugin.getLogger().warning("Could not check the pending transfer before releasing "
                                + request.player() + ": " + rollbackError.getMessage());
                    } else if (removed == 1L) {
                        BukkitTaskScheduler.execute(plugin, () -> plugin.getUserManager().abortSectorTransfer(player, request.operation()));
                    }
                    return null;
                }).thenCompose(ignored -> CompletableFuture.failedFuture(error)));
    }

    static String normalizeSectorName(String name) {
        return name == null ? null : name.trim().toLowerCase(Locale.ROOT);
    }

    static boolean isAllowedTransferKey(UUID playerUuid, String key) {
        return playerUuid != null && key != null
                && (key.equals("player:final_teleport_target:" + playerUuid)
                || key.equals("player:is_respawning:" + playerUuid));
    }

    // 🔥 TUTAJ JEST BRAKUJĄCA METODA 🔥
    /**
     * Oblicza odległość gracza do najbliższej krawędzi sektora, w którym się znajduje.
     * @param location Aktualna lokalizacja gracza.
     * @return Odległość w blokach do najbliższej granicy.
     */
    public double distanceToClosestBorder(Location location) {
        Sector sector = getSector(location.getBlockX(), location.getBlockZ());
        if (sector == null) {
            // Jeśli gracz jest poza sektorem, zwracamy dużą wartość, aby bossbar się nie pokazywał
            return Double.MAX_VALUE;
        }

        int x = location.getBlockX();
        int z = location.getBlockZ();

        // Obliczamy odległości do 4 krawędzi sektora
        double distToNorth = z - sector.getMinZ();
        double distToSouth = sector.getMaxZ() - z;
        double distToWest = x - sector.getMinX();
        double distToEast = sector.getMaxX() - x;

        // Zwracamy najmniejszą z tych odległości
        return Math.min(Math.min(distToNorth, distToSouth), Math.min(distToWest, distToEast));
    }

    public Collection<Sector> getSECTORS() {
        return List.copyOf(sectors.values());
    }

    public Location getSectorSpawnLocation(Sector sector) {
        if (sector == null) return null;
        World world = Bukkit.getWorlds().stream().findFirst().orElse(null);
        if (world == null) return null;
        double centerX = (sector.getMinX() + sector.getMaxX()) / 2.0;
        double centerZ = (sector.getMinZ() + sector.getMaxZ()) / 2.0;
        double y = world.getHighestBlockYAt((int) centerX, (int) centerZ) + 1.5;
        return new Location(world, centerX, y, centerZ, 0, 0);
    }
}
