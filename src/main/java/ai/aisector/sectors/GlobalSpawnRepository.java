package ai.aisector.sectors;

import ai.aisector.database.MongoDBManager;
import ai.aisector.database.RedisManager;
import ai.aisector.listeners.GlobalSpawnData;
import ai.aisector.shared.RedisChannels;
import com.mongodb.WriteConcern;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;

import java.util.concurrent.CompletableFuture;

/** One configured writer for the spawn shared by /spawn, /setspawnsector and respawn. */
public final class GlobalSpawnRepository {
    private static final String SETTINGS = "network_settings";
    private static final String GLOBAL_SPAWN = "global-spawn";
    private final MongoDBManager mongo;
    private final RedisManager redis;
    private final boolean useMongo;
    private final String bootstrap;
    private CompletableFuture<Void> initialized;

    public GlobalSpawnRepository(MongoDBManager mongo, RedisManager redis, String storage, String bootstrap) {
        this.mongo = mongo;
        this.redis = redis;
        useMongo = switch (storage) {
            case "mongo" -> true;
            case "redis" -> false;
            default -> throw new IllegalArgumentException("Invalid global-spawn.storage: expected redis or mongo");
        };
        this.bootstrap = bootstrap;
        if (useMongo && !bootstrap.isBlank()) GlobalSpawnData.parse(bootstrap);
        else initialized = CompletableFuture.completedFuture(null);
    }

    private synchronized CompletableFuture<Void> initialize() {
        if (initialized == null || initialized.isCompletedExceptionally()) {
            initialized = mongo.executeAsync(() -> mongo.getCollection(SETTINGS).withWriteConcern(WriteConcern.MAJORITY)
                    .updateOne(Filters.eq("_id", GLOBAL_SPAWN), Updates.setOnInsert("location", bootstrap),
                            new UpdateOptions().upsert(true))).thenApply(result -> null);
        }
        return initialized;
    }

    public CompletableFuture<String> read() {
        if (!useMongo) return redis.getAsync(RedisChannels.GLOBAL_SPAWN);
        return initialize().thenCompose(ignored -> mongo.findOneAsync(SETTINGS, Filters.eq("_id", GLOBAL_SPAWN)))
                .thenApply(document -> document == null ? null : document.getString("location"));
    }

    public CompletableFuture<Void> write(String payload) {
        GlobalSpawnData.parse(payload);
        if (!useMongo) return redis.setAsync(RedisChannels.GLOBAL_SPAWN, payload).thenApply(ignored -> null);
        return initialize().thenCompose(ignored -> mongo.executeAsync(() -> mongo.getCollection(SETTINGS)
                .withWriteConcern(WriteConcern.MAJORITY)
                .updateOne(Filters.eq("_id", GLOBAL_SPAWN), Updates.set("location", payload),
                        new UpdateOptions().upsert(true)))).thenApply(result -> null);
    }
}
