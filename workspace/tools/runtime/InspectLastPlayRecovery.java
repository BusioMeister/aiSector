import ai.aisector.listeners.TransferSaveReceipt;
import ai.aisector.shared.database.GuildWriteLocks;
import ai.aisector.shared.database.MongoDatabaseManager;
import ai.aisector.shared.database.SectorTransfers;
import ai.aisector.shared.net.SectorTransferRequest;
import com.mongodb.ReadConcern;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Inspects stopped, isolated copies and only finalizes a handoff proven by the current Paper save. */
class InspectLastPlayRecovery {
    public static void main(String[] args) throws Exception {
        boolean report = args.length == 3 && args[0].equals("--report");
        boolean complete = args.length == 7 && args[0].equals("--complete-saved-transfer");
        if ((!report && !complete) || !args[2].matches("lastplay_migration_[A-Za-z0-9_]{1,36}"))
            throw new IllegalArgumentException("Expected --report <port> <copy-db> or --complete-saved-transfer <port> <copy-db>"
                    + " <copy-root> <world> <player-uuid> <operation-uuid>");
        int port = Integer.parseInt(args[1]);
        if (port < 30_000 || port > 65_535) throw new IllegalArgumentException("Expected dedicated loopback copy port >= 30000");
        try (var mongo = new MongoDatabaseManager("mongodb://127.0.0.1:" + port + "/?serverSelectionTimeoutMS=5000", args[2])) {
            if (report) report(mongo);
            else complete(mongo, Path.of(args[3]), args[4], UUID.fromString(args[5]), UUID.fromString(args[6]));
        }
    }

    private static void report(MongoDatabaseManager mongo) {
        var active = Filters.in("phase", "PREPARED", "ROUTING", "CLAIMED");
        for (var row : mongo.getCollection("sector_transfers").withReadConcern(ReadConcern.MAJORITY).find(active)
                .projection(Projections.include("operation", "source", "destination", "phase"))) {
            System.out.printf("TRANSFER player=%s operation=%s %s -> %s phase=%s%n", row.get("_id"),
                    row.getString("operation"), row.getString("source"), row.getString("destination"), row.getString("phase"));
        }
        for (var row : mongo.getCollection("death_backups").withReadConcern(ReadConcern.MAJORITY)
                .find(Filters.exists("restore_recipient"))
                .projection(Projections.include("restore_recipient", "restore_consumer", "restore_queue_until"))) {
            System.out.printf("BACKUP id=%s recipient=%s claimed=%s until=%s%n", row.get("_id"),
                    row.getString("restore_recipient"), row.containsKey("restore_consumer"), row.get("restore_queue_until"));
        }
        for (var row : mongo.getCollection(GuildWriteLocks.COLLECTION).withReadConcern(ReadConcern.MAJORITY).find()
                .projection(Projections.include("owner", "acquiredAt"))) {
            System.out.printf("GUILD_LOCK scope=%s owner=%s acquired=%s%n",
                    row.get("_id"), row.getString("owner"), row.get("acquiredAt"));
        }
        System.out.println("LASTPLAY_RECOVERY_REPORT_DONE");
    }

    private static void complete(MongoDatabaseManager mongo, Path root, String world, UUID player, UUID operation)
            throws Exception {
        var transfers = new SectorTransfers(mongo);
        var transfer = transfers.read(player).get(10, TimeUnit.SECONDS);
        if (transfer == null || !operation.equals(transfer.route().operation()))
            throw new IllegalStateException("Current transfer does not match the requested operation");
        var route = transfer.route();
        if (!SectorTransferRequest.isDurableRoute(route.source(), route.destination(), route.exit()))
            throw new IllegalStateException("Transfer is outside the LastPlay layout");
        if (transfer.phase() == SectorTransfers.Phase.COMPLETED) {
            System.out.println("LASTPLAY_TRANSFER_ALREADY_COMPLETED " + operation);
            return;
        }
        if (transfer.phase() != SectorTransfers.Phase.CLAIMED || transfer.destinationSession() == null)
            throw new IllegalStateException("Only a claimed transfer can be completed using the Paper save");
        var file = savedPlayer(root, route.destination(), world, player);
        TransferSaveReceipt.verify(file, operation);
        if (!transfers.complete(route, transfer.destinationSession()).get(10, TimeUnit.SECONDS))
            throw new IllegalStateException("Transfer changed during inspection");
        System.out.println("LASTPLAY_TRANSFER_COMPLETED " + operation);
    }

    private static Path savedPlayer(Path root, String destination, String world, UUID player) throws IOException {
        if (!world.matches("[A-Za-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("Expected the destination primary world directory name");
        Path file = root.toRealPath().resolve(destination).resolve(world)
                .resolve("players").resolve("data").resolve(player + ".dat");
        Path real = file.toRealPath();
        if (!real.equals(file)) throw new IllegalArgumentException("Expected the current player save directly in the destination copy");
        return real;
    }
}
