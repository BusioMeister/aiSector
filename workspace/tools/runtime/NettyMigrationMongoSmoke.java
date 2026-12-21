import ai.aisector.database.MongoDBManager;
import ai.aisector.listeners.GlobalSpawnData;
import ai.aisector.sectors.GlobalSpawnRepository;
import ai.aisector.shared.database.PrivateMessagePreferences;
import ai.aisector.shared.database.NetworkBans;
import ai.aisector.shared.database.MaintenanceAccess;
import ai.aisector.shared.database.SectorTransfers;
import ai.aisector.shared.database.PendingBackups;
import ai.aisector.shared.database.GuildWriteLocks;
import org.bson.Document;
import org.bson.types.ObjectId;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Run only with a fresh, isolated Mongo process. Does not connect to Redis. */
class NettyMigrationMongoSmoke {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        if (port < 30_000 || port > 65_535) throw new IllegalArgumentException("Expected a dedicated smoke port");
        String uri = "mongodb://127.0.0.1:" + port + "/?serverSelectionTimeoutMS=3000";
        String database = "lastplay_netty_smoke_" + UUID.randomUUID().toString().replace("-", "");
        String initial = """
                {"sector":"Spawn","x":2050.5,"y":126,"z":2050.5,"yaw":180,"pitch":0}
                """;
        String updated = initial.replace("2050.5", "2052.5");
        UUID player = UUID.randomUUID(), sender = UUID.randomUUID();
        String ip = "192.0.2.10";
        long now = System.currentTimeMillis();

        try (var mongo = new MongoDBManager(uri, database)) {
            var spawn = new GlobalSpawnRepository(mongo, null, "mongo", initial);
            require(GlobalSpawnData.parse(spawn.read().get(5, TimeUnit.SECONDS)).x() == 2050.5, "initial spawn");
            spawn.write(updated).get(5, TimeUnit.SECONDS);
            var preferences = new PrivateMessagePreferences(mongo);
            require(preferences.toggle(player).get(5, TimeUnit.SECONDS), "disable PM");
            var bans = new NetworkBans(mongo);
            bans.index().get(5, TimeUnit.SECONDS);
            bans.put(new NetworkBans.Ban("ip", ip, "Player", "reason", "operator", now, -1, "ip-ban"))
                    .get(5, TimeUnit.SECONDS);
            bans.put(new NetworkBans.Ban("user", player.toString(), "Player", "reason", "operator", now, now - 1, "too-old"))
                    .get(5, TimeUnit.SECONDS);
            require(bans.active(player, ip).get(5, TimeUnit.SECONDS).type().equals("ip"), "expired UUID ban falls back to IP");
            bans.put(new NetworkBans.Ban("user", player.toString(), "Player", "reason", "operator", now, -1, "new"))
                    .get(5, TimeUnit.SECONDS);
            var maintenance = new MaintenanceAccess(mongo);
            maintenance.change(player, true).get(5, TimeUnit.SECONDS);
            require(maintenance.enabled(true).get(5, TimeUnit.SECONDS).entries().contains(player.toString()),
                    "enabled maintenance retains whitelist");
        }
        try (var mongo = new MongoDBManager(uri, database)) {
            var spawn = new GlobalSpawnRepository(mongo, null, "mongo", initial);
            require(GlobalSpawnData.parse(spawn.read().get(5, TimeUnit.SECONDS)).x() == 2052.5, "bootstrap overwrote newer spawn");
            var preferences = new PrivateMessagePreferences(mongo);
            require(preferences.blocks(player, sender, false).get(5, TimeUnit.SECONDS), "persisted disable");
            require(!preferences.blocks(player, sender, true).get(5, TimeUnit.SECONDS), "permission bypass");
            var a = preferences.toggle(player);
            var b = new PrivateMessagePreferences(mongo).toggle(player);
            require(a.get(5, TimeUnit.SECONDS) != b.get(5, TimeUnit.SECONDS), "atomic toggles");
            require(preferences.blocks(player, sender, false).get(5, TimeUnit.SECONDS), "result after two toggles");
            var bans = new NetworkBans(mongo);
            require(bans.active(player, ip).get(5, TimeUnit.SECONDS).generation().equals("new"), "reban survives restart and wins over IP");
            require(bans.list("user", 10).get(5, TimeUnit.SECONDS).size() == 1, "ban list");
            require(bans.remove("user", player.toString()).get(5, TimeUnit.SECONDS) == 1, "unban");
            require(bans.active(player, ip).get(5, TimeUnit.SECONDS).type().equals("ip"), "unban preserves IP ban");
            var maintenance = new MaintenanceAccess(mongo);
            require(maintenance.read().get(5, TimeUnit.SECONDS).enabled(), "maintenance state survives restart");
            maintenance.change(player, false).get(5, TimeUnit.SECONDS);
            var enabled = maintenance.read().get(5, TimeUnit.SECONDS);
            require(enabled.enabled() && enabled.entries().isEmpty(), "removal cannot disable maintenance");
            require(!maintenance.enabled(false).get(5, TimeUnit.SECONDS).enabled(), "disable maintenance");
        }
        checkSectorTransfers(uri, database);
        checkPendingBackups(uri, database);
        checkGuildWriteLocks(uri, database);
        System.out.println("NETTY_MIGRATION_MONGO_OK");
    }

    private static void checkGuildWriteLocks(String uri, String database) throws Exception {
        String scope = "aisector:guild:create:TEST";
        String token = UUID.randomUUID().toString();
        try (var mongo = new MongoDBManager(uri, database); var other = new MongoDBManager(uri, database)) {
            var west = new GuildWriteLocks(mongo, "GameWest");
            var east = new GuildWriteLocks(other, "GameEast");
            var first = mongo.executeAsync(() -> west.tryAcquire(scope, token));
            var second = other.executeAsync(() -> east.tryAcquire(scope, token));
            boolean westWon = await(first);
            require(westWon != await(second), "only one sector holds the guild lock");
            require(!(westWon ? east : west).release(scope, token), "another owner cannot release the guild lock");
            if (!westWon) {
                require(east.release(scope, token), "first owner can release");
                require(west.tryAcquire(scope, token), "next owner can acquire");
            }
        }
        try (var mongo = new MongoDBManager(uri, database)) {
            var restarted = new GuildWriteLocks(mongo, "GameWest-new-instance");
            var original = new GuildWriteLocks(mongo, "GameWest");
            require(!restarted.tryAcquire(scope, "restart"), "restart does not silently take a lock");
            require(!restarted.release(scope, token), "new process may not release old lock");
            require(original.release(scope, token), "own token can release persistent lock");
            require(restarted.tryAcquire(scope, "restart"), "next owner can acquire after release");
            require(!original.release(scope, token), "old release cannot clear next operation");
            require(restarted.release(scope, "restart"), "clean release");
        }
    }

    private static void checkPendingBackups(String uri, String database) throws Exception {
        UUID player = UUID.randomUUID(), session = UUID.randomUUID();
        ObjectId first = new ObjectId(), second = new ObjectId();
        PendingBackups.Pickup pickup;
        try (var mongo = new MongoDBManager(uri, database); var other = new MongoDBManager(uri, database)) {
            for (var id : java.util.List.of(first, second))
                await(mongo.insertOneAsync("death_backups", new Document("_id", id).append("victim_uuid", player.toString())
                        .append("restored_by", "Nikt").append("inventory_data", "payload-" + id)));
            var one = new PendingBackups(mongo);
            var two = new PendingBackups(other);
            var left = one.queue(first, player, "Admin", "first");
            var right = two.queue(second, player, "Admin", "second");
            require(java.util.Set.of(await(left), await(right)).equals(java.util.Set.of(PendingBackups.Schedule.QUEUED,
                    PendingBackups.Schedule.RECIPIENT_BUSY)), "one queued restore wins and one is busy");
            var accepted = await(one.claim(player, session));
            require(accepted != null && accepted.consumer().equals(session), "claim queued restore");
            require(await(two.claim(player, UUID.randomUUID())) == null, "other session cannot apply a claimed backup");
            require(await(one.releaseUnapplied(accepted)), "release an unstarted restore on disconnect");
            pickup = await(two.claim(player, UUID.randomUUID()));
            require(pickup != null && pickup.inventory().equals("payload-" + pickup.backup()), "reclaim the original payload");
            require(!await(one.complete(accepted)), "stale consumer cannot complete newer restore");
        }
        try (var mongo = new MongoDBManager(uri, database)) {
            var backups = new PendingBackups(mongo);
            require(await(backups.claim(player, UUID.randomUUID())) == null, "uncertain restore is not replayed after restart");
            var otherBackup = pickup.backup().equals(first) ? second : first;
            require(await(backups.queue(otherBackup, player, "Admin", "other")) == PendingBackups.Schedule.RECIPIENT_BUSY,
                    "unresolved restore blocks replacement");
            var interrupted = await(backups.findClaimed(player));
            require(interrupted != null && interrupted.backup().equals(pickup.backup())
                    && interrupted.consumer().equals(pickup.consumer()) && interrupted.inventory() == null,
                    "recovery reads only the claim identity after restart");
            require(await(backups.complete(interrupted)), "original consumer can be completed using a verified receipt");
            require(await(backups.findClaimed(player)) == null, "completed backup has no interrupted claim");
            require(await(backups.queue(pickup.backup(), player, "Admin", "replayed")) == PendingBackups.Schedule.ALREADY_USED,
                    "completed restore is never queued again");
            require(await(backups.queue(otherBackup, player, "Admin", "other")) == PendingBackups.Schedule.QUEUED,
                    "losing backup remains eligible after the prior restore");
        }
    }

    private static void checkSectorTransfers(String uri, String database) throws Exception {
        UUID player = UUID.randomUUID(), sourceSession = UUID.randomUUID();
        UUID arrival = UUID.randomUUID(), competingArrival = UUID.randomUUID();
        var route = new SectorTransfers.Route(player, UUID.randomUUID(), sourceSession, "Spawn", "GameWest", "spawn-button");
        var competingRoute = new SectorTransfers.Route(player, UUID.randomUUID(), sourceSession, "Spawn", "GameEast", "spawn-warmup");
        var payload = new SectorTransfers.Payload("inventory-and-flight", "seam-or-teleport-target", null);
        UUID winner;
        try (var mongo = new MongoDBManager(uri, database);
             var other = new MongoDBManager(uri, database)) {
            var transfers = new SectorTransfers(mongo);
            var concurrent = new SectorTransfers(other);
            require(await(transfers.prepare(route, null, payload)), "prepare transfer");
            require(!await(concurrent.prepare(competingRoute, null, payload)), "second transfer cannot overwrite prepared payload");
            require(!await(transfers.claim(route, "GameWest", arrival)), "claim requires routing");
            var wrongSession = new SectorTransfers.Route(player, route.operation(), UUID.randomUUID(),
                    "Spawn", "GameWest", "spawn-button");
            require(!await(concurrent.startRouting(wrongSession)), "stale source session");
            var a = transfers.startRouting(route);
            var b = concurrent.startRouting(route);
            require(await(a) != await(b), "exactly one proxy routing transition");
            require(!await(transfers.cancelPrepared(route)), "source cannot unfreeze after dispatch");
            require(!await(transfers.claim(route, "GameEast", arrival)), "wrong backend cannot claim");
            var first = transfers.claim(route, "GameWest", arrival);
            var second = concurrent.claim(route, "GameWest", competingArrival);
            boolean firstWon = await(first);
            require(firstWon != await(second), "exactly one arrival claims the snapshot");
            winner = firstWon ? arrival : competingArrival;
            require(!await(transfers.cancelFailedRoute(route)), "proxy cannot cancel claimed transfer");
        }
        try (var mongo = new MongoDBManager(uri, database)) {
            var transfers = new SectorTransfers(mongo);
            var next = new SectorTransfers.Route(player, UUID.randomUUID(), winner, "GameWest", "GameEast", "-");
            var claimed = await(transfers.read(player));
            require(claimed.phase() == SectorTransfers.Phase.CLAIMED && claimed.destinationSession().equals(winner)
                    && claimed.payload().equals(payload), "unresolved snapshot survives restart");
            require(!await(transfers.prepare(next, route.operation(), payload)), "unresolved claim fences next transfer");
            require(!await(transfers.complete(route, winner.equals(arrival) ? competingArrival : arrival)),
                    "stale arrival cannot commit");
            require(await(transfers.complete(route, winner)), "winner commits");
            var completed = await(transfers.read(player));
            require(completed.phase() == SectorTransfers.Phase.COMPLETED && completed.payload() == null,
                    "terminal fence retained, payload removed");
            require(await(transfers.prepare(next, route.operation(), payload)), "next transfer replaces terminal slot");
            require(!await(transfers.complete(route, winner)), "old completion cannot touch new transfer");
            require(await(transfers.startRouting(next)), "second routing");
            require(await(transfers.cancelFailedRoute(next)), "confirmed routing failure can be cancelled");
            require(!await(transfers.claim(next, "GameEast", UUID.randomUUID())), "late claim cannot replay cancelled transfer");
            require(!await(transfers.prepare(route, null, payload)), "late prepare cannot resurrect old snapshot");
            var recovery = new SectorTransfers.Route(player, UUID.randomUUID(), winner, "GameWest", "GameEast", "-");
            require(await(transfers.prepare(recovery, next.operation(), payload)), "prepare recoverable seam");
            require(await(transfers.startRouting(recovery)), "route recoverable seam");
            require(await(transfers.claim(recovery, "GameEast", arrival)), "first join reserves seam");
            require(!await(transfers.releaseUnapplied(recovery, competingArrival)), "different session cannot release a claim");
            require(await(transfers.releaseUnapplied(recovery, arrival)), "disconnection before apply releases the claim");
            require(await(transfers.claim(recovery, "GameEast", competingArrival)), "reconnected destination claims same payload");
            require(!await(transfers.complete(recovery, arrival)), "old arrival cannot consume recovered seam");
            require(await(transfers.complete(recovery, competingArrival)), "reconnected destination completes once");
            var spawnExit = new SectorTransfers.Route(player, UUID.randomUUID(), winner, "Spawn", "GameWest", "spawn-button");
            require(await(transfers.prepare(spawnExit, recovery.operation(), payload)), "prepare Spawn button exit");
            require(await(transfers.startRouting(spawnExit)), "start Spawn button exit");
            require(await(transfers.redirectFailedLanding(spawnExit)), "no safe landing redirects the unclaimed snapshot");
            var returning = await(transfers.read(player));
            require(returning.route().destination().equals("Spawn") && returning.payload().snapshot().equals(payload.snapshot()),
                    "return retains the original inventory");
            require(!await(transfers.claim(spawnExit, "GameWest", arrival)), "discarded game route cannot consume snapshot");
            require(!await(transfers.cancelFailedRoute(returning.route())), "return cannot discard the player's saved inventory");
            require(await(transfers.claim(returning.route(), "Spawn", arrival)), "Spawn claims the return");
            require(await(transfers.complete(returning.route(), arrival)), "Spawn completes the return");
            var respawn = new SectorTransfers.Route(player, UUID.randomUUID(), winner, "GameWest", "Spawn", "respawn");
            var respawnPayload = new SectorTransfers.Payload("post-death-inventory", "spawn-coordinates", "true");
            require(await(transfers.prepare(respawn, spawnExit.operation(), respawnPayload)), "queue durable respawn");
            require(await(transfers.startRouting(respawn)), "route durable respawn");
            require(!await(transfers.claim(respawn, "GameEast", arrival)), "respawn only reaches the staged Spawn");
            require(await(transfers.claim(respawn, "Spawn", arrival)), "Spawn claims the post-death inventory");
            require(await(transfers.read(player)).payload().equals(respawnPayload), "death marker and new inventory arrive together");
            require(await(transfers.complete(respawn, arrival)), "durable respawn completes");

            var admin = new SectorTransfers.Route(player, UUID.randomUUID(), winner, "GameWest", "GameEast", "admin-tp");
            require(await(transfers.prepare(admin, respawn.operation(), new SectorTransfers.Payload(null, "target", null))),
                    "reserve admin transfer before source saves");
            require(!await(transfers.startRouting(admin)), "cannot route unfilled reservation");
            require(!await(transfers.attachAdminSnapshot(admin, "inventory", "other-target")), "cannot change reserved target");
            require(await(transfers.attachAdminSnapshot(admin, "inventory", "target")), "source attaches a snapshot");
            require(!await(transfers.attachAdminSnapshot(admin, "new-inventory", "target")), "duplicate save cannot replace snapshot");
            require(await(transfers.startRouting(admin)), "route now has a snapshot");
            require(await(transfers.claim(admin, "GameEast", arrival)), "destination claims admin snapshot");
            require(await(transfers.read(player)).payload().equals(new SectorTransfers.Payload("inventory", "target", null)),
                    "destination receives only the original saved snapshot");
            require(await(transfers.complete(admin, arrival)), "admin transfer completes");
        }
    }

    private static <T> T await(CompletableFuture<T> result) throws Exception {
        return result.get(5, TimeUnit.SECONDS);
    }

    private static void require(boolean passed, String label) {
        if (!passed) throw new AssertionError(label);
    }
}
