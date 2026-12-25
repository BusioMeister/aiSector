package ai.aisector;

import ai.aisector.cobblex.CobbleXListener;
import ai.aisector.cobblex.CobbleXManager;
import ai.aisector.commands.*;
import ai.aisector.database.MongoDBManager;
import ai.aisector.database.MySQLManager;
import ai.aisector.drop.DropGuiListener;
import ai.aisector.drop.StoneDropListener;
import ai.aisector.generators.GeneratorManager;
import ai.aisector.guilds.GuildManager;
import ai.aisector.guilds.GuildTagManager;
import ai.aisector.listeners.*;
import ai.aisector.shared.packet.*;
import ai.aisector.sectors.player.*;
import ai.aisector.sectors.SectorManager;
import ai.aisector.sectors.SectorStatsPublisher;
import ai.aisector.sectors.player.GlobalPlayerManager;
import ai.aisector.shared.net.TelemetryClient;
import ai.aisector.shared.net.TelemetrySettings;
import ai.aisector.shared.net.SectorNotice;
import ai.aisector.shared.net.SectorQuery;
import ai.aisector.sectors.WorldBorderManager;
import ai.aisector.skills.MiningLevelManager;
import ai.aisector.task.ActionBarTask;
import ai.aisector.task.LocalTeleportWarmupTask;
import ai.aisector.task.OnlinePlayersPublisherTask;
import ai.aisector.user.UserManager;
import ai.aisector.scoreboard.ScoreboardManager;

import ai.aisector.utils.GlobalChatPlugin;
import ai.aisector.utils.BukkitTaskScheduler;
import ai.aisector.utils.Messages;
import com.google.gson.JsonObject;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class SectorPlugin extends JavaPlugin {

    private SectorManager sectorManager;
    private ai.aisector.sectors.GlobalSpawnRepository globalSpawn;
    private ai.aisector.shared.database.NetworkBans networkBans;
    private ai.aisector.shared.database.PendingBackups pendingBackups;
    private ai.aisector.shared.database.SectorTransfers durableSeams;
    private WorldBorderManager worldBorderManager;
    private VanishManager vanishManager;
    private BukkitTask publisherTask;
    private final Map<UUID, String> playerDeathSectors = new HashMap<>();
    private final Map<UUID, ai.aisector.ranking.DeathNotice> deathNotices = new HashMap<>();
    private final ai.aisector.ranking.CombatTitle combatTitle = new ai.aisector.ranking.CombatTitle(this);
    private ai.aisector.tab.NetworkTabList tabList;
    private MongoDBManager mongoDBManager;
    private ai.aisector.guilds.GuildOperationLock guildLocks;
    private UserManager userManager;
    private volatile MySQLManager mySQLManager;
    private final Object mySQLLifecycleLock = new Object();
    private boolean disabling;
    private final ExecutorService schematicLoader = new ThreadPoolExecutor(2, 2, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(64), runnable -> {
                Thread thread = new Thread(runnable, "aiSector-schematic-loader");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    private final Set<CompletableFuture<Void>> pendingSchematicPastes = ConcurrentHashMap.newKeySet();
    private ScoreboardManager scoreboardManager;
    private GuildManager guildManager;


    private MiningLevelManager miningLevelManager;
    private ai.aisector.generators.GeneratorManager generatorManager;
    private CobbleXManager cobbleXManager;
    private GuildTagManager guildTagManager;
    private CombatLogoutListener combatLogout;
    private ShutdownCheckpoint shutdownCheckpoint;
    private PlayerDeathListener deathListener;
    private ai.aisector.guilds.GuildTools guildTools;
    private ai.aisector.guilds.GuildIncognito guildIncognito;
    private TelemetryClient telemetryClient;
    private final java.util.Map<SectorQuery.Kind, java.util.function.Consumer<String>> noticeHandlers =
            new java.util.concurrent.ConcurrentHashMap<>();

    public boolean isShutdownDraining() { return shutdownCheckpoint != null && shutdownCheckpoint.draining(); }
    public void suspendCombatForShutdown() {
        if (combatLogout != null) combatLogout.suspendForShutdown();
    }
    public GeneratorManager getGeneratorManager() { return generatorManager; }
    public CompletableFuture<Void> pendingDeathBackups() {
        return deathListener == null ? CompletableFuture.completedFuture(null) : deathListener.checkpoint();
    }

    public boolean isCombatTagged(Player player) {
        return combatLogout != null && combatLogout.active(player);
    }

    public boolean isCombatLogoutDeath(Player player) {
        return combatLogout != null && combatLogout.isLogoutDeath(player);
    }

    public Player lastCombatAttacker(Player victim) {
        return combatLogout == null ? null : combatLogout.lastPlayerToHit(victim);
    }

    public void refreshCombatBypass(Player player) {
        if (combatLogout != null) combatLogout.refreshBypass(player);
    }


    @Override
    public void onEnable() {
        saveDefaultConfig();
        ai.aisector.utils.RuntimeConfigValidation.validate(getConfig().getValues(true));
        if (!new File(getDataFolder(), "permissions.yml").exists()) {
            saveResource("permissions.yml", false);
        }
        getDataFolder().mkdirs();
        try {
            Messages.initialize(getDataFolder().toPath());
        } catch (java.io.IOException error) {
            getLogger().warning("Could not load messages.properties; defaults remain active: " + error.getMessage());
        }

        File schemFolder = new File(getDataFolder(), "schematics");
        if (!schemFolder.exists()) schemFolder.mkdirs();

        File cxFile = new File(getDataFolder(), "cobblex.yml");
        if (!cxFile.exists()) {
            saveResource("cobblex.yml", false);
        }
        // Inicjalizacja managerów
        if (getConfig().getBoolean("mysql.enabled", false)) {
            String host = getConfig().getString("mysql.host", "127.0.0.1");
            int port = getConfig().getInt("mysql.port", 3306);
            String database = getConfig().getString("mysql.database", "minecraft");
            String username = getConfig().getString("mysql.username", "minecraft");
            String password = getConfig().getString("mysql.password", "");
            initializeMySQLAsync(host, port, database, username, password);
        }

        mongoDBManager = new MongoDBManager(
                getConfig().getString("mongodb.uri", "mongodb://127.0.0.1:27017"),
                getConfig().getString("mongodb.database", "users")
        );
        pendingBackups = new ai.aisector.shared.database.PendingBackups(mongoDBManager);
        this.generatorManager = new GeneratorManager(this);
        this.cobbleXManager = new CobbleXManager(this);

        guildLocks = new ai.aisector.guilds.GuildOperationLock(mongoDBManager,
                getConfig().getString("this-sector-name", ""), getLogger());
        globalSpawn = new ai.aisector.sectors.GlobalSpawnRepository(mongoDBManager,
                getConfig().getString("global-spawn.bootstrap-json", ""));
        sectorManager = new SectorManager(this);
        CoreCommand core = new CoreCommand(this);
        getCommand("core").setExecutor(core);
        getCommand("core").setTabCompleter(core);
        worldBorderManager = new WorldBorderManager(sectorManager::isLockedSpawnBackend);

        userManager = new UserManager(this);
        scoreboardManager = new ScoreboardManager(this);
        vanishManager = new VanishManager(this);
        miningLevelManager = new MiningLevelManager(this); // Przeniesiono tutaj!
        guildManager = new GuildManager(this);
        guildTagManager = new GuildTagManager(this, userManager, guildManager);
        guildManager.whenReady().whenComplete((ignored, error) -> {
            if (error != null) {
                getLogger().severe("Guild cache is unavailable: " + error.getMessage());
                return;
            }
            try {
                getServer().getScheduler().runTask(this, () -> guildTagManager.refreshAllOnline());
            } catch (RuntimeException ignoredShutdown) {
                // The plugin may be shutting down while the initial guild cache is loading.
            }
        });
        // Rejestracja komend
        getCommand("pastetest").setExecutor(new PasteTestCommand(this));
        getCommand("enderchest").setExecutor(new EnderchestCommand());
        getCommand("clear").setExecutor(new ClearInventoryCommand());
        getCommand("repair").setExecutor(new RepairCommand());
        getCommand("naprawkilof").setExecutor(new NaprawKilofCommand());
        getCommand("gamemode").setExecutor(new GameModeCommand());
        getCommand("weather").setExecutor(new WeatherCommand(this));
        getCommand("time").setExecutor(new TimeCommand(this));
        getCommand("tppos").setExecutor(new TpposCommand(this));
        getCommand("backup").setExecutor(new BackupCommand(this, mongoDBManager));
        var statsCommand = new ai.aisector.ranking.AdminStatsCommand(this);
        getCommand("astats").setExecutor(statsCommand);
        getCommand("astats").setTabCompleter(statsCommand);
        getCommand("sethome").setExecutor(new SetHomeCommand(this, mongoDBManager));
        getCommand("home").setExecutor(new HomeCommand(this, mongoDBManager));
        getCommand("lvl").setExecutor(new LevelCommand(this,miningLevelManager));
        getCommand("ct").setExecutor(new CraftingCommand());
        getCommand("ban").setExecutor(new BanCommand(this));
        getCommand("banip").setExecutor(new BanIpCommand(this));
        getCommand("unban").setExecutor(new UnbanCommand(this));
        getCommand("banlist").setExecutor(new BanListCommand(this));
        getCommand("kick").setExecutor(new KickCommand(this));



        getCommand("alert").setExecutor(new AlertCommand(this));
        getCommand("fly").setExecutor(new FlyCommand(this));
        getCommand("speed").setExecutor(new SpeedCommand(this));
        getCommand("heal").setExecutor(new HealCommand());
        getCommand("god").setExecutor(new GodCommand(this));
        var preferences = new ai.aisector.shared.database.PrivateMessagePreferences(mongoDBManager);
        getCommand("wyjebane").setExecutor(new WyjebaneCommand(this, preferences));
        getCommand("v").setExecutor(new VanishCommand(this,vanishManager));
        getCommand("spawn").setExecutor(new SpawnCommand(this));
        getCommand("drop").setExecutor(new DropCommand(this));
        getCommand("cx").setExecutor(new ai.aisector.cobblex.CobbleXCommand(this));
        getCommand("gildia").setExecutor(new ai.aisector.guilds.GuildCommand(this));
        getCommand("ga").setExecutor(new ai.aisector.guilds.GuildAdminCommand(this));

        getCommand("sectorinfo").setExecutor(new SectorInfoCommand(this));
        getCommand("setspawnsector").setExecutor(new SetSpawnSectorCommand(this));
        getCommand("tp").setExecutor(new TpCommand(this));
        getCommand("s").setExecutor(new SummonCommand(this));
        getCommand("invsee").setExecutor(new InvseeCommand());
        getServer().getPluginManager().registerEvents(new InvseeGuiListener(), this);


        getCommand("tpa").setExecutor(new TpaCommand(this));
        getCommand("tpaccept").setExecutor(new TpacceptCommand(this));
        getCommand("sektor").setExecutor(new SektorCommand(this));
        getCommand("send").setExecutor(new SendCommand(this));
        getCommand("vserver").setExecutor(new ServerCommand(this));

        getCommand("tp").setTabCompleter(new TpTabCompleter());
        getCommand("s").setTabCompleter(new TpTabCompleter());
        getCommand("tpa").setTabCompleter(new TpTabCompleter());
        getCommand("send").setTabCompleter(new TpTabCompleter());
        getCommand("sektor").setTabCompleter(new TpTabCompleter());

        getCommand("ban").setTabCompleter(new TpTabCompleter());
        getCommand("banip").setTabCompleter(new TpTabCompleter());
        getCommand("unban").setTabCompleter(new TpTabCompleter());
        getCommand("kick").setTabCompleter(new TpTabCompleter());
        String thisSectorName = getConfig().getString("this-sector-name");
        if (!java.util.Set.of("Spawn", "GameWest", "GameEast").contains(thisSectorName == null ? "" : thisSectorName))
            throw new IllegalStateException("LastPlay requires this-sector-name: Spawn, GameWest or GameEast");
        try {
            var settings = new TelemetrySettings(getDataFolder().toPath());
            durableSeams = new ai.aisector.shared.database.SectorTransfers(mongoDBManager);
            telemetryClient = new TelemetryClient(settings.endpoint(), settings.tls(false),
                    snapshot -> GlobalPlayerManager.updatePlayerList(snapshot.names()), this::receiveSectorNotice,
                    vanishManager::acceptNettySnapshot);
            new SectorStatsPublisher(telemetryClient).runTaskTimer(this, 100L, 100L);
        } catch (java.io.IOException | RuntimeException error) {
            throw new IllegalStateException("Could not configure sector telemetry", error);
        }
        networkBans = new ai.aisector.shared.database.NetworkBans(mongoDBManager);
        networkBans.index().exceptionally(error -> {
            getLogger().warning("Could not index network bans: " + error.getMessage());
            return null;
        });
        core.subscribe();
        // Rejestracja listenerów eventów Bukkit
        getServer().getPluginManager().registerEvents(new CobbleXListener(this, cobbleXManager), this);
        var guildProtection = new ai.aisector.guilds.GuildRegionListener(this);
        getServer().getPluginManager().registerEvents(guildProtection, this);
        guildTools = new ai.aisector.guilds.GuildTools(this, guildProtection);
        getServer().getPluginManager().registerEvents(guildTools, this);
        var customItems = new CustomItemsCommand(this, guildTools);
        getCommand("ci").setExecutor(customItems);
        getServer().getPluginManager().registerEvents(customItems, this);
        for (String name : List.of("ppa", "ghistoria", "guildtool")) getCommand(name).setExecutor(guildTools);
        guildIncognito = new ai.aisector.guilds.GuildIncognito(this);
        guildIncognito.start();
        getServer().getPluginManager().registerEvents(new UserDataListener(this), this);
        getServer().getPluginManager().registerEvents(new PlayerDataListener(this), this);
        getServer().getPluginManager().registerEvents(new PlayerListener(this), this);
        new ai.aisector.sectors.SpawnMobControl(this, sectorManager);
        tabList = new ai.aisector.tab.NetworkTabList(this, miningLevelManager);
        getServer().getPluginManager().registerEvents(tabList, this);
        tabList.start();
        getServer().getPluginManager().registerEvents(new ai.aisector.sectors.LockedSpawnListener(this), this);
        getServer().getPluginManager().registerEvents(new GuiClickListener(), this);
        getServer().getPluginManager().registerEvents(new StoneDropListener(this, miningLevelManager), this);
        getServer().getPluginManager().registerEvents(new DropGuiListener(this), this);
        var respawnListener = new PlayerRespawnListener(this, sectorManager);
        getServer().getPluginManager().registerEvents(respawnListener, this);
        onSectorNotice(SectorQuery.Kind.GLOBAL_SPAWN_CHANGED, ignored -> respawnListener.invalidateGlobalSpawn());
        getServer().getPluginManager().registerEvents(new VanishPlayerListener(this,vanishManager), this);
        var operatorSync = new ai.aisector.listeners.OperatorSyncListener(this);
        getServer().getPluginManager().registerEvents(operatorSync, this);
        onSectorNotice(SectorQuery.Kind.OP_SYNC, operatorSync::receive);
        deathListener = new PlayerDeathListener(this, mongoDBManager, sectorManager);
        getServer().getPluginManager().registerEvents(deathListener, this);
        combatLogout = new CombatLogoutListener(this);
        getServer().getPluginManager().registerEvents(combatLogout, this);
        getServer().getPluginManager().registerEvents(new BackupGuiListener(this, mongoDBManager), this);
        getServer().getPluginManager().registerEvents(new SetHomeGuiListener(this, mongoDBManager, sectorManager), this);
        getServer().getPluginManager().registerEvents(new HomeGuiListener(mongoDBManager, sectorManager, this), this);
        getServer().getPluginManager().registerEvents(new ai.aisector.guilds.GuildPvpListener(this), this);
        startSectorListeners();
        registerPackets();
        getServer().getPluginManager().registerEvents(
                new ai.aisector.listeners.GeneratorListener(this, this.generatorManager), this);
        ai.aisector.generators.GeneratorItems.registerRecipes(this);
        getServer().getScheduler().runTask(this, () -> this.generatorManager.loadAll());
        getServer().getScheduler().runTask(this, sectorManager::warmGameSeam);
        new GlobalChatPlugin(this).register();
        new ActionBarTask(this).runTaskTimer(this, 0L, 20L);
        startPlayerPublisher(); // Uruchomienie wysyłania listy graczy
    }

    private void initializeMySQLAsync(String host, int port, String database, String username, String password) {
        Thread initializer = new Thread(() -> {
            MySQLManager manager = null;
            try {
                synchronized (mySQLLifecycleLock) {
                    if (disabling) return;
                }
                manager = new MySQLManager(host, port, database, username, password);
                manager.createTables();
                synchronized (mySQLLifecycleLock) {
                    if (disabling) {
                        manager.close();
                        manager = null;
                    } else {
                        mySQLManager = manager;
                        manager = null;
                    }
                }
            } catch (RuntimeException exception) {
                getLogger().severe("Could not initialize optional MySQL storage: " + exception.getMessage());
            } finally {
                if (manager != null) manager.close();
            }
        }, "aiSector-mysql-initializer");
        initializer.setDaemon(true);
        initializer.start();
    }

    private void startSectorListeners() {
        String thisSectorName = getConfig().getString("this-sector-name");
        shutdownCheckpoint = new ShutdownCheckpoint(this);
        getServer().getPluginManager().registerEvents(shutdownCheckpoint, this);
        onSectorNotice(SectorQuery.Kind.SHUTDOWN_ACTION, shutdownCheckpoint::onAction);
        var commands = new CommandResponseListener(this, sectorManager);
        onSectorNotice(SectorQuery.Kind.DURABLE_ADMIN_SAVE, sectorManager::acceptDurableAdminSave);
        onSectorNotice(SectorQuery.Kind.TRANSFER_CANCEL, commands::onTransferCancellation);
        onSectorNotice(SectorQuery.Kind.ADMIN_TP_LOOKUP, commands::onAdminLookup);
        onSectorNotice(SectorQuery.Kind.WEATHER, commands::onWeather);
        onSectorNotice(SectorQuery.Kind.TIME, commands::onTime);
        onSectorNotice(SectorQuery.Kind.DEATH, message -> BukkitTaskScheduler.execute(this,
                () -> ai.aisector.ranking.DeathAnnouncements.broadcast(this, message)));
        onSectorNotice(SectorQuery.Kind.WAYPOINT, guildTools::receiveWaypoint);
        onSectorNotice(SectorQuery.Kind.GUILD_DELETED, message -> {
                try {
                    ai.aisector.guilds.GuildDeletionNotice invalidation =
                            ai.aisector.guilds.GuildDeletionNotice.parse(message);
                    String tag = invalidation.tag();
                    String generation = invalidation.generation();
                    guildManager.refreshAfterRemoteDeletion(tag, generation).whenComplete((guild, error) -> {
                        BukkitTaskScheduler.execute(SectorPlugin.this, () -> {
                            if (error != null) {
                                getLogger().warning("Could not apply remote guild deletion for " + tag + ": "
                                        + error.getMessage());
                                return;
                            }
                            if (guild == null) userManager.clearGuildMembership(tag);
                            guildTagManager.refreshAllOnline();
                        });
                    });
                } catch (RuntimeException exception) {
                    getLogger().warning("Ignoring invalid guild deletion message: " + exception.getMessage());
                }
        });
        onSectorNotice(SectorQuery.Kind.GUILD_CHANGED, message -> {
                if (message == null || !message.matches("[A-Za-z0-9_-]{1,64}:[A-Z0-9]{2,5}")) return;
                String[] payload = message.split(":", 2);
                if (thisSectorName.equalsIgnoreCase(payload[0])) return;
                String tag = payload[1];
                guildManager.refreshRemoteChange(tag).exceptionally(error -> {
                    getLogger().warning("Could not refresh guild " + tag + ": " + error.getMessage());
                    return null;
                });
        });
        Bukkit.getScheduler().runTaskTimer(this, guildManager::reconcileMissedChanges, 600L, 600L);
    }

    private void startPlayerPublisher() {
        publisherTask = new OnlinePlayersPublisherTask(telemetryClient).runTaskTimer(this, 0L, 100L);
    }

    private void registerPackets() {
        registerTpaDelivery(TpaInitiateWarmupPacket.class, SectorQuery.Kind.TPA_WARMUP, p -> {
            Player requester = Bukkit.getPlayer(p.requesterName);
            if (requester == null || !requester.getUniqueId().toString().equals(p.requesterUuid)) return;

            JsonObject targetLocation = new JsonObject();
            targetLocation.addProperty("world", p.world);
            targetLocation.addProperty("x", p.x);
            targetLocation.addProperty("y", p.y);
            targetLocation.addProperty("z", p.z);
            targetLocation.addProperty("yaw", p.yaw);
            targetLocation.addProperty("pitch", p.pitch);

            new ai.aisector.task.TeleportWarmupTask(requester, targetLocation, p.targetServerName, this).start();
        });
        onSectorNotice(SectorQuery.Kind.ALERT, message -> BukkitTaskScheduler.execute(this, () -> broadcastAlert(message)));
        registerTpaDelivery(LocalTpaTeleportPacket.class, SectorQuery.Kind.TPA_LOCAL, p -> {
            Player playerToTeleport = Bukkit.getPlayer(p.playerToTeleportName);
            if (playerToTeleport == null
                    || !playerToTeleport.getUniqueId().toString().equals(p.playerToTeleportUuid)) return;

            World world = Bukkit.getWorld(p.world);
            if (world == null) return;

            Location targetLocation = new Location(world, p.x, p.y, p.z, p.yaw, p.pitch);

            new LocalTeleportWarmupTask(
                    playerToTeleport,
                    targetLocation,
                        (p.message != null && !p.message.isEmpty()) ? p.message : Messages.text("teleport.completed"),
                    this.sectorManager,
                    this.worldBorderManager,
                    this
            ).start();
        });

    }

    private <T extends ai.aisector.shared.Packet> void registerTpaDelivery(Class<T> type,
            SectorQuery.Kind kind, java.util.function.Consumer<T> handler) {
        var gson = new com.google.gson.Gson();
        onSectorNotice(kind, message -> {
            T packet = gson.fromJson(message, type);
            if (packet != null) BukkitTaskScheduler.execute(this, () -> handler.accept(packet));
        });
    }

    @Override
    public void onDisable() {
        MySQLManager mysqlToClose;
        synchronized (mySQLLifecycleLock) {
            disabling = true;
            mysqlToClose = mySQLManager;
            mySQLManager = null;
        }
        IllegalStateException schematicShutdown = new IllegalStateException("Plugin disabled during schematic paste");
        pendingSchematicPastes.forEach(future -> future.completeExceptionally(schematicShutdown));
        shutdownStep("schematic loader", schematicLoader::shutdownNow);
        shutdownStep("teleport warmups", ai.aisector.task.TeleportWarmupRegistry::clearAll);
        if (guildIncognito != null) shutdownStep("incognito labels", guildIncognito::close);
        if (guildTools != null) shutdownStep("guild waypoints", guildTools::close);
        if (telemetryClient != null) shutdownStep("Netty telemetry", telemetryClient::close);
        if (sectorManager != null) shutdownStep("seam chunk tickets", sectorManager::stopWarmingGameSeam);

        if (this.publisherTask != null && !this.publisherTask.isCancelled()) {
            shutdownStep("online player publisher", this.publisherTask::cancel);
        }
        if (worldBorderManager != null) {
            shutdownStep("world border cache", worldBorderManager::clearAll);
        }
        if (userManager != null) {
            shutdownStep("online user snapshots", userManager::saveOnlineUsers);
            shutdownStep("user persistence queue", userManager::close);
        }
        if (guildManager != null) shutdownStep("guild persistence queue", guildManager::saveAll);
        if (this.generatorManager != null) {
            shutdownStep("generator persistence queue", this.generatorManager::saveAll);
        }
        if (mysqlToClose != null) shutdownStep("MySQL", mysqlToClose::close);
        if (mongoDBManager != null) shutdownStep("MongoDB", mongoDBManager::close);
    }

    private void shutdownStep(String step, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException exception) {
            getLogger().severe("Shutdown step '" + step + "' failed; continuing cleanup: "
                    + exception.getMessage());
        }
    }




    // Gettery
    public void pasteSchematic(Player player, String schematicName) throws Exception {
        pasteSchematic(player.getLocation(), schematicName);
    }

    public void pasteSchematic(Location location, String schematicName) throws Exception {
        Class<?> pasterClass;
        try {
            pasterClass = Class.forName("ai.aisector.utils.SchematicPaster");
        } catch (ClassNotFoundException exception) {
            throw new IllegalStateException("Schematic support is unavailable. Install a compatible WorldEdit build.", exception);
        }
        Object paster = pasterClass.getConstructor(File.class)
                .newInstance(new File(getDataFolder(), "schematics"));
        pasterClass.getMethod("pasteSchem", Location.class, String.class)
                .invoke(paster, location, schematicName);
    }

    /** Reads schematic data off-thread, then performs the Bukkit/WorldEdit paste on the server thread. */
    public CompletableFuture<Void> pasteSchematicAsync(Location location, String schematicName) {
        if (location == null || location.getWorld() == null) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Schematic target must have a world"));
        }
        if (!getServer().getPluginManager().isPluginEnabled("WorldEdit")) {
            return CompletableFuture.failedFuture(new IllegalStateException("WorldEdit is not enabled"));
        }

        final Class<?> pasterClass;
        final Object paster;
        final java.lang.reflect.Method readMethod;
        final java.lang.reflect.Method pasteMethod;
        final Location target = location.clone();
        try {
            pasterClass = Class.forName("ai.aisector.utils.SchematicPaster");
            paster = pasterClass.getConstructor(File.class)
                    .newInstance(new File(getDataFolder(), "schematics"));
            readMethod = pasterClass.getMethod("readSchem", String.class);
            pasteMethod = java.util.Arrays.stream(pasterClass.getMethods())
                    .filter(method -> method.getName().equals("pasteClipboard")
                            && method.getParameterCount() == 2
                            && method.getParameterTypes()[0] == Location.class)
                    .findFirst()
                    .orElseThrow(() -> new NoSuchMethodException("pasteClipboard(Location, Clipboard)"));
        } catch (ReflectiveOperationException | LinkageError exception) {
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Schematic support is unavailable. Install a compatible WorldEdit build.", exception));
        }

        CompletableFuture<Void> result = new CompletableFuture<>();
        pendingSchematicPastes.add(result);
        result.whenComplete((ignored, error) -> pendingSchematicPastes.remove(result));

        CompletableFuture<Object> loaded;
        try {
            loaded = CompletableFuture.supplyAsync(() -> {
                try {
                    return readMethod.invoke(paster, schematicName);
                } catch (ReflectiveOperationException exception) {
                    throw new java.util.concurrent.CompletionException(exception.getCause() == null
                            ? exception : exception.getCause());
                }
            }, schematicLoader);
        } catch (RejectedExecutionException exception) {
            result.completeExceptionally(exception);
            return result;
        }

        loaded.whenComplete((clipboard, loadError) -> {
            if (result.isDone()) return;
            try {
                getServer().getScheduler().runTask(this, () -> {
                    if (result.isDone()) return;
                    if (loadError != null) {
                        result.completeExceptionally(unwrapCompletionError(loadError));
                        return;
                    }
                    try {
                        pasteMethod.invoke(paster, target, clipboard);
                        result.complete(null);
                    } catch (ReflectiveOperationException exception) {
                        result.completeExceptionally(exception.getCause() == null ? exception : exception.getCause());
                    }
                });
            } catch (RuntimeException schedulerError) {
                result.completeExceptionally(schedulerError);
            }
        });
        return result;
    }

    private Throwable unwrapCompletionError(Throwable error) {
        Throwable current = error;
        while (current instanceof java.util.concurrent.CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }
    public Map<UUID, String> getPlayerDeathSectors() { return playerDeathSectors; }
    public Map<UUID, ai.aisector.ranking.DeathNotice> getDeathNotices() { return deathNotices; }
    public ai.aisector.ranking.CombatTitle getCombatTitle() { return combatTitle; }
    public ai.aisector.tab.NetworkRanking getCachedRanking() { return tabList.currentRanking(); }
    public ai.aisector.guilds.GuildOperationLock getGuildLocks() { return guildLocks; }
    public ai.aisector.shared.database.PendingBackups getPendingBackups() { return pendingBackups; }

    public ai.aisector.shared.database.SectorTransfers getDurableSeams() { return durableSeams; }
    public ai.aisector.sectors.GlobalSpawnRepository getGlobalSpawn() { return globalSpawn; }
    public ai.aisector.shared.database.NetworkBans getNetworkBans() { return networkBans; }

    public void publishVanishSnapshot(ai.aisector.shared.net.VanishPresence snapshot) {
        if (telemetryClient != null) telemetryClient.publish(snapshot);
    }
    public CompletableFuture<String> querySector(SectorQuery.Kind kind, String argument) {
        return telemetryClient == null
                ? CompletableFuture.failedFuture(new IllegalStateException("Sector Netty is not configured"))
                : telemetryClient.query(kind, argument);
    }

    public CompletableFuture<Long> publishSectorNotice(SectorQuery.Kind kind, String message) {
        return querySector(kind, message).thenApply(Long::parseLong);
    }

    public void onSectorNotice(SectorQuery.Kind kind, java.util.function.Consumer<String> handler) {
        noticeHandlers.put(kind, handler);
    }

    private void broadcastAlert(String message) {
        Bukkit.broadcast(LegacyComponentSerializer.legacySection().deserialize(message));
    }

    private void receiveSectorNotice(SectorNotice notice) {
        var handler = noticeHandlers.get(notice.kind());
        if (handler != null) handler.accept(notice.payload());
    }
    public SectorManager getSectorManager() { return sectorManager; }
    public MySQLManager getMySQLManager() {
        return mySQLManager;
    }
    public MiningLevelManager getSkillsManager() {return miningLevelManager;}
    public MongoDBManager getMongoDBManager() {
        return mongoDBManager;
    }
    public WorldBorderManager getWorldBorderManager() {
        return this.worldBorderManager;
    }
    public UserManager getUserManager() {
        return this.userManager;
    }
    public ai.aisector.cobblex.CobbleXManager getCobbleXManager() { return cobbleXManager; }
    public ScoreboardManager getScoreboardManager() {return scoreboardManager;}
    public GuildManager getGuildManager() {
        return guildManager;
    }
    public GuildTagManager getGuildTagManager() {return guildTagManager;}
}
