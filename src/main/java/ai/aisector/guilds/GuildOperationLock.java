package ai.aisector.guilds;

import ai.aisector.database.MongoDBManager;
import ai.aisector.database.RedisManager;
import ai.aisector.shared.database.GuildWriteLocks;
import redis.clients.jedis.params.SetParams;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** The same lock namespace and storage selection for guild documents and profile membership. */
public final class GuildOperationLock {
    public static final String TERRITORY = "aisector:guild:territory-create";
    private static final String RELEASE = "if redis.call('get', KEYS[1]) == ARGV[1] then "
            + "return redis.call('del', KEYS[1]) else return 0 end";
    private final MongoDBManager mongo;
    private final RedisManager redis;
    private final GuildWriteLocks persistent;
    private final Logger logger;

    public GuildOperationLock(MongoDBManager mongo, RedisManager redis, String storage, String sector, Logger logger) {
        this.mongo = mongo;
        this.redis = redis;
        this.logger = logger;
        persistent = switch (storage) {
            case "mongo" -> new GuildWriteLocks(mongo, sector + "/" + UUID.randomUUID());
            case "redis" -> null;
            default -> throw new IllegalArgumentException("Invalid guilds.lock-storage: expected redis or mongo");
        };
    }

    public static String tagKey(String tag) { return "aisector:guild:create:" + tag; }

    public CompletableFuture<Boolean> tryAcquireAsync(String key, String token) {
        if (persistent != null) return mongo.executeAsync(() -> persistent.tryAcquire(key, token));
        return redis.executeAsync(jedis -> "OK".equals(jedis.set(key, token, SetParams.setParams().nx().px(120_000))));
    }

    public void releaseAsync(String key, String token) {
        var release = persistent == null ? redis.executeAsync(jedis -> jedis.eval(RELEASE, List.of(key), List.of(token)))
                : mongo.executeAsync(() -> persistent.release(key, token));
        release.exceptionally(error -> {
            warnRelease(key, error);
            return null;
        });
    }

    public boolean acquireForMutation(String key, String token) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            if (persistent != null) {
                if (persistent.tryAcquire(key, token)) return true;
            } else {
                try (var jedis = redis.getJedis()) {
                    if ("OK".equals(jedis.set(key, token, SetParams.setParams().nx().px(120_000)))) return true;
                }
            }
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        return false;
    }

    public void release(String key, String token) {
        try {
            if (persistent != null) {
                persistent.release(key, token);
            } else {
                try (var jedis = redis.getJedis()) {
                    jedis.eval(RELEASE, List.of(key), List.of(token));
                }
            }
        } catch (RuntimeException error) {
            warnRelease(key, error);
        }
    }

    private void warnRelease(String key, Throwable error) {
        logger.warning("Could not release guild lock " + key + ": " + error.getMessage());
    }
}
