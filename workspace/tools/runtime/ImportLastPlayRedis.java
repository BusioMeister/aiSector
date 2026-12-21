import ai.aisector.internal.redis.Jedis;
import ai.aisector.internal.redis.params.ScanParams;
import ai.aisector.listeners.GlobalSpawnData;
import ai.aisector.shared.RedisChannels;
import ai.aisector.shared.database.NetworkBans;
import ai.aisector.shared.database.PrivateMessagePreferences;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Filters;
import org.bson.Document;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Rehearse cutover against stopped, isolated database copies. Redis is read-only. */
class ImportLastPlayRedis {
    private record Entry(String collection, Document data) {
        Object id() { return data.get("_id"); }
    }

    public static void main(String[] args) {
        if (args.length != 4 || !Set.of("--preview", "--apply").contains(args[0])
                || !args[3].matches("lastplay_migration_[A-Za-z0-9_]{1,36}"))
            throw new IllegalArgumentException("Expected --preview or --apply, Redis copy port, Mongo copy port, lastplay_migration_<name>");
        int redisPort = copyPort(args[1]);
        int mongoPort = copyPort(args[2]);
        boolean apply = args[0].equals("--apply");
        try (var redis = new Jedis("127.0.0.1", redisPort, 5_000);
             var mongo = MongoClients.create("mongodb://127.0.0.1:" + mongoPort + "/?serverSelectionTimeoutMS=5000")) {
            String password = System.getenv("LASTPLAY_MIGRATION_REDIS_PASSWORD");
            if (password != null && !password.isEmpty()) redis.auth(password);
            assertNoInFlightState(redis);
            var entries = readEntries(redis);
            var database = mongo.getDatabase(args[3]).withWriteConcern(WriteConcern.MAJORITY);
            List<Entry> missing = new ArrayList<>();
            int conflicts = 0;
            for (var entry : entries) {
                var existing = database.getCollection(entry.collection()).find(Filters.eq("_id", entry.id())).first();
                if (existing == null) missing.add(entry);
                else if (!matches(entry, existing)) conflicts++;
            }
            System.out.printf("Source rows: %d; missing: %d; identical: %d; conflicts: %d%n",
                    entries.size(), missing.size(), entries.size() - missing.size() - conflicts, conflicts);
            if (conflicts != 0) throw new IllegalStateException("Import refused: existing Mongo rows differ from Redis");
            if (!apply) return;
            assertNoInFlightState(redis);
            for (var entry : missing) insert(database, entry);
            System.out.printf("IMPORT_LASTPLAY_REDIS_OK (%d missing rows processed)%n", missing.size());
        }
    }

    private static int copyPort(String value) {
        int port = Integer.parseInt(value);
        if (port < 30_000 || port > 65_535) throw new IllegalArgumentException("Expected dedicated loopback copy port >= 30000");
        return port;
    }

    private static List<Entry> readEntries(Jedis redis) {
        var result = new ArrayList<Entry>();
        String spawn = redis.get(RedisChannels.GLOBAL_SPAWN);
        if (spawn != null) {
            GlobalSpawnData.parse(spawn);
            result.add(new Entry("network_settings", new Document("_id", "global-spawn").append("location", spawn)));
        }
        var whitelist = redis.smembers("whitelist:players").stream().map(ImportLastPlayRedis::uuid).sorted().toList();
        result.add(new Entry("network_settings", new Document("_id", "maintenance-access")
                .append("enabled", redis.exists("maintenance:enabled")).append("entries", whitelist)));
        String pm = "pm_disabled:";
        for (String key : scan(redis, pm + "*")) {
            result.add(new Entry(PrivateMessagePreferences.COLLECTION,
                    new Document("_id", uuid(key.substring(pm.length()))).append("disabled", true)));
        }
        readBans(redis, result, "user");
        readBans(redis, result, "ip");
        return result;
    }

    private static void readBans(Jedis redis, List<Entry> result, String type) {
        String prefix = "ban:" + type + ":";
        long now = System.currentTimeMillis();
        for (String key : scan(redis, prefix + "*")) {
            var ban = redis.hgetAll(key);
            if (ban.isEmpty()) continue;
            long expires = Long.parseLong(ban.getOrDefault("expires_at", "-1"));
            if (expires != -1 && expires <= now) continue;
            String subject = key.substring(prefix.length());
            if (type.equals("user")) uuid(subject);
            else InetAddress.ofLiteral(subject);
            long created = Long.parseLong(ban.getOrDefault("created_at", "0"));
            String generation = ban.getOrDefault("ban_id", "legacy-" + created);
            result.add(new Entry(NetworkBans.COLLECTION, new Document("_id", type + ":" + subject)
                    .append("type", type).append("subject", subject)
                    .append("name", ban.getOrDefault("name", subject)).append("reason", ban.getOrDefault("reason", "Brak"))
                    .append("bannedBy", ban.getOrDefault("banned_by", "unknown"))
                    .append("createdAt", created).append("expiresAt", expires).append("generation", generation)));
        }
    }

    private static void assertNoInFlightState(Jedis redis) {
        for (String pattern : List.of("player:data:*", "player:sector_transfer:*", "player:transfer_save_request:*",
                "player:final_teleport_target:*", "player:force_sector_spawn:*", "player:is_respawning:*",
                "player:pending_backup:*", "aisector:guild:create:*", "aisector:guild:territory-create")) {
            if (!scan(redis, pattern).isEmpty())
                throw new IllegalStateException("Import refused: resolve outstanding keys matching " + pattern);
        }
    }

    private static Set<String> scan(Jedis redis, String pattern) {
        String cursor = "0";
        var keys = new LinkedHashSet<String>();
        var params = new ScanParams().match(pattern).count(500);
        do {
            var page = redis.scan(cursor, params);
            keys.addAll(page.getResult());
            cursor = page.getCursor();
        } while (!cursor.equals("0"));
        return keys;
    }

    private static String uuid(String value) {
        if (!UUID.fromString(value).toString().equals(value)) throw new IllegalArgumentException("Expected canonical player UUID");
        return value;
    }

    private static boolean matches(Entry entry, Document existing) {
        if (entry.id().equals("global-spawn")) {
            String location = existing.getString("location");
            return location != null && !location.isBlank()
                    && GlobalSpawnData.parse(location).equals(GlobalSpawnData.parse(entry.data().getString("location")));
        }
        if (entry.id().equals("maintenance-access"))
            return entry.data().getBoolean("enabled").equals(existing.getBoolean("enabled", false))
                    && Set.copyOf(entry.data().getList("entries", String.class))
                    .equals(Set.copyOf(existing.getList("entries", String.class, List.of())));
        return entry.data().entrySet().stream().allMatch(field -> java.util.Objects.equals(field.getValue(), existing.get(field.getKey())));
    }

    private static void insert(MongoDatabase database, Entry entry) {
        var collection = database.getCollection(entry.collection());
        try {
            collection.insertOne(entry.data());
        } catch (MongoWriteException conflict) {
            if (conflict.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) throw conflict;
            var current = collection.find(Filters.eq("_id", entry.id())).first();
            if (current == null || !matches(entry, current))
                throw new IllegalStateException("Destination changed during import; no existing row was overwritten");
        }
    }
}
