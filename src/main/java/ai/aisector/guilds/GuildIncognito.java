package ai.aisector.guilds;

import ai.aisector.SectorPlugin;
import ai.aisector.utils.Messages;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.scoreboard.Team;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public final class GuildIncognito {
    public static final String CHAT_IDENTITY = "[A-Za-z0-9_]{1,16}(?:~[0-9a-f-]{36})?";
    private final SectorPlugin plugin;
    private final Map<UUID, TextDisplay> labels = new HashMap<>();

    public GuildIncognito(SectorPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 2L, 3L);
        plugin.getCommand("incognito").setExecutor((sender, cmd, alias, args) -> {
            if (!(sender instanceof Player player) || plugin.isShutdownDraining()
                    || plugin.getUserManager().isTransferPending(player) || plugin.getUserManager().isArriving(player)) return true;
            var user = plugin.getUserManager().getUser(player);
            if (user == null) return true;
            user.setIncognito(!user.isIncognito());
            refresh();
            player.sendMessage(Messages.text(user.isIncognito() ? "incognito.enabled" : "incognito.disabled", alias(player.getUniqueId())));
            return true;
        });
    }

    public static String alias(UUID id) {
        return "ID" + String.format(java.util.Locale.ROOT, "%06X", id.hashCode() & 0xFFFFFF);
    }

    public static String chatIdentity(SectorPlugin plugin, Player player) {
        var user = plugin.getUserManager().getUser(player);
        return user != null && user.isIncognito() ? player.getName() + "~" + player.getUniqueId() : player.getName();
    }

    public static boolean mayReveal(SectorPlugin plugin, Player viewer, UUID subject, String tag) {
        if (viewer.getUniqueId().equals(subject)) return true;
        Guild guild = tag.isEmpty() ? null : plugin.getGuildManager().getGuild(tag);
        return guild != null && !plugin.getGuildManager().permissionsRefreshing(tag)
                && !plugin.getGuildManager().isPersistencePending(tag)
                && guild.getMembers().contains(subject) && guild.allows(viewer.getUniqueId(), GuildRank.Right.INCOGNITO_SEE);
    }

    private void refresh() {
        if (plugin.isShutdownDraining()) return;
        var online = Bukkit.getOnlinePlayers();
        for (Player viewer : online) {
            Team team = viewer.getScoreboard().getTeam("hidden_identity");
            if (team != null) for (String entry : team.getEntries()) {
                Player target = Bukkit.getPlayerExact(entry);
                if (target == null || !shouldMask(viewer, target)) {
                    team.removeEntry(entry);
                    if (target != null) plugin.getGuildTagManager().updateTagsFor(viewer);
                }
            }
        }
        labels.entrySet().removeIf(entry -> {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && active(player) && entry.getValue().isValid() && player.getWorld() == entry.getValue().getWorld()) return false;
            entry.getValue().remove();
            return true;
        });
        for (Player target : online) {
            if (!active(target)) continue;
            var pos = target.getLocation().add(0, target.getHeight() + .32, 0);
            var label = labels.computeIfAbsent(target.getUniqueId(), id -> target.getWorld().spawn(pos, TextDisplay.class, entity -> {
                entity.text(Component.text("[???] " + alias(id)));
                entity.setBillboard(Display.Billboard.CENTER);
                entity.setDefaultBackground(true);
                entity.setSeeThrough(false);
                entity.setViewRange(.75f);
                entity.setTeleportDuration(3);
                entity.setVisibleByDefault(false);
                entity.setPersistent(false);
            }));
            label.teleport(pos);
            for (Player viewer : online) {
                if (shouldMask(viewer, target)) {
                    Team team = viewer.getScoreboard().getTeam("hidden_identity");
                    if (team == null) team = viewer.getScoreboard().registerNewTeam("hidden_identity");
                    team.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.NEVER);
                    if (!team.hasEntry(target.getName())) team.addEntry(target.getName());
                    if (viewer.canSee(target) && viewer.getWorld() == target.getWorld()) viewer.showEntity(plugin, label);
                    else viewer.hideEntity(plugin, label);
                } else viewer.hideEntity(plugin, label);
            }
        }
    }

    boolean shouldMask(Player viewer, Player target) {
        var user = plugin.getUserManager().getUser(target);
        return user != null && user.isIncognito()
                && !mayReveal(plugin, viewer, target.getUniqueId(), user.hasGuild() ? user.getGuildTag() : "");
    }

    private boolean active(Player player) {
        var user = plugin.getUserManager().getUser(player);
        return user != null && user.isIncognito() && !player.isDead();
    }

    public void close() {
        labels.values().forEach(TextDisplay::remove);
        labels.clear();
    }
}
