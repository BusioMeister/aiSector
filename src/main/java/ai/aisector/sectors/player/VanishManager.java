package ai.aisector.sectors.player;

import ai.aisector.SectorPlugin;
import ai.aisector.shared.net.VanishPresence;
import ai.aisector.utils.BukkitTaskScheduler;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public class VanishManager {

    private final SectorPlugin plugin;
    private final VanishTagManager tagManager; // <-- NOWE POLE
    private static final Set<UUID> vanishedPlayers = ConcurrentHashMap.newKeySet();
    private final VanishNetworkStateCache networkVanishes = new VanishNetworkStateCache();
    public VanishManager(SectorPlugin plugin) {
        this.plugin = plugin;
        this.tagManager = new VanishTagManager(); // Inicjalizujemy tag manager
        Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            reconcileLocalViews();
            publishNettySnapshot();
        }, 20L, 20L);
    }

    public static boolean isVanished(Player player) {
        return vanishedPlayers.contains(player.getUniqueId());
    }

    // Nowa metoda do pobierania listy ukrytych graczy
    public static Set<Player> getVanishedPlayers() {
        return vanishedPlayers.stream()
                .map(Bukkit::getPlayer)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
    }

    public void vanish(Player admin) {
        networkVanishes.clear(admin.getUniqueId());
        vanishedPlayers.add(admin.getUniqueId());
        tagManager.setVanishedTag(admin.getName()); // <-- APLIKUJ TAG
        publishNettySnapshot();

        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
            if (!onlinePlayer.hasPermission("aisector.command.vanish.see")) {
                onlinePlayer.hidePlayer(plugin, admin);
            }
        }
    }

    public void unvanish(Player admin) {
        networkVanishes.clear(admin.getUniqueId());
        vanishedPlayers.remove(admin.getUniqueId());
        tagManager.removeVanishedTag(admin.getName()); // <-- USUŃ TAG
        publishNettySnapshot();

        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
            onlinePlayer.showPlayer(plugin, admin);
        }
    }

    public void handlePlayerJoin(Player joiningPlayer) {
        // Pokazujemy dołączającemu adminowi tagi graczy, którzy już są w vanish
        if (joiningPlayer.hasPermission("aisector.command.vanish.see")) {
            tagManager.updateTagsForJoiningStaff(joiningPlayer);
            networkVanishes.snapshot().values().forEach(name -> tagManager.setVanishedTag(name));
        }

        // Ukrywamy przed dołączającym graczem adminów będących w vanish
        for (UUID vanishedUUID : vanishedPlayers) {
            Player vanishedAdmin = Bukkit.getPlayer(vanishedUUID);
            if (vanishedAdmin != null) {
                if (!joiningPlayer.hasPermission("aisector.command.vanish.see")) {
                    joiningPlayer.hidePlayer(plugin, vanishedAdmin);
                }
            }
        }
    }

    private void publishNettySnapshot() {
        var players = new java.util.HashMap<UUID, String>();
        for (Player player : getVanishedPlayers()) {
            if (players.size() == VanishPresence.MAX_SECTOR) break;
            players.put(player.getUniqueId(), player.getName());
        }
        plugin.publishVanishSnapshot(new VanishPresence(players));
    }

    public void acceptNettySnapshot(VanishPresence snapshot) {
        BukkitTaskScheduler.execute(plugin, () -> {
            networkVanishes.replaceSnapshot(networkVanishes.revision(), snapshot.players(), Set.copyOf(vanishedPlayers));
            reconcileLocalViews();
        });
    }

    private void reconcileLocalViews() {
        java.util.Set<String> names = new java.util.HashSet<>(networkVanishes.snapshot().values());
        for (UUID uuid : vanishedPlayers) {
            Player hidden = Bukkit.getPlayer(uuid);
            if (hidden == null) continue;
            names.add(hidden.getName());
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                if (viewer.hasPermission("aisector.command.vanish.see")) viewer.showPlayer(plugin, hidden);
                else viewer.hidePlayer(plugin, hidden);
            }
        }
        for (Player viewer : Bukkit.getOnlinePlayers()) tagManager.reconcileViewer(viewer, names);
    }

    /** Apply a validated update received from another backend (must run on the server thread). */
    public void applyNetworkVanish(UUID playerUuid, String playerName, boolean vanished) {
        if (vanished) {
            networkVanishes.setVanished(playerUuid, playerName);
            tagManager.setVanishedTag(playerName);
        } else {
            networkVanishes.clear(playerUuid);
            tagManager.removeVanishedTag(playerName);
        }
    }

    /** Cleans only this backend's live Bukkit state; disconnect is not an unvanish transition. */
    public void handlePlayerQuit(Player player) {
        boolean removed = vanishedPlayers.remove(player.getUniqueId());
        if (removed) publishNettySnapshot();
        tagManager.removeVanishedTag(player.getName());
        for (Player onlinePlayer : Bukkit.getOnlinePlayers()) {
            onlinePlayer.showPlayer(plugin, player);
        }
    }
}
