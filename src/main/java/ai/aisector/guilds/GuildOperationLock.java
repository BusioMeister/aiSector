package ai.aisector.guilds;

import ai.aisector.database.MongoDBManager;
import ai.aisector.shared.database.GuildWriteLocks;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/** The same lock namespace and storage selection for guild documents and profile membership. */
public final class GuildOperationLock {
    public static final String TERRITORY = "aisector:guild:territory-create";
    private final MongoDBManager mongo;
    private final GuildWriteLocks persistent;
    private final Logger logger;

    public GuildOperationLock(MongoDBManager mongo, String sector, Logger logger) {
        this.mongo = mongo;
        this.logger = logger;
        persistent = new GuildWriteLocks(mongo, sector + "/" + UUID.randomUUID());
    }

    public static String tagKey(String tag) { return "aisector:guild:create:" + tag; }

    public CompletableFuture<Boolean> tryAcquireAsync(String key, String token) {
        return mongo.executeAsync(() -> persistent.tryAcquire(key, token));
    }

    public void releaseAsync(String key, String token) {
        var release = mongo.executeAsync(() -> persistent.release(key, token));
        release.exceptionally(error -> {
            warnRelease(key, error);
            return null;
        });
    }

    public boolean acquireForMutation(String key, String token) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            if (persistent.tryAcquire(key, token)) return true;
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        return false;
    }

    public void release(String key, String token) {
        try {
            persistent.release(key, token);
        } catch (RuntimeException error) {
            warnRelease(key, error);
        }
    }

    private void warnRelease(String key, Throwable error) {
        logger.warning("Could not release guild lock " + key + ": " + error.getMessage());
    }
}
