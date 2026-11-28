package ai.aisector.ranking;

import ai.aisector.utils.Messages;

import ai.aisector.SectorPlugin;
import ai.aisector.guilds.Guild;
import ai.aisector.guilds.GuildIncognito;
import ai.aisector.tab.NetworkRanking;
import ai.aisector.user.User;
import ai.aisector.utils.BukkitTaskScheduler;
import com.mongodb.client.model.Projections;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class CombatRanking {
    private final SectorPlugin plugin;

    public CombatRanking(SectorPlugin plugin) { this.plugin = plugin; }

    public Integer refundableLoss(Player victim, Player killer) {
        var users = plugin.getUserManager();
        User profile = users.getUser(victim);
        if (profile == null || users.isTransferPending(victim)) return null;
        User attacker = killer == null || killer.equals(victim) ? null : users.getUser(killer);
        if (sameGuild(guild(killer, attacker), guild(victim, profile))) return null;
        return attacker == null || users.isTransferPending(killer) ? 0
                : Rating.loss(attacker.getRating(), profile.getRating());
    }

    private record Standing(UUID id, String name, int points, int deaths) {
        Standing(Player player, User profile) {
            this(player.getUniqueId(), player.getName(), profile.getRating(), profile.getDeaths());
        }
        NetworkRanking.Entry entry() {
            return new NetworkRanking.Entry(id.toString(), name, points, deaths);
        }
    }

    public CompletableFuture<Void> onDeath(Player victim, Player killer) {
        var users = plugin.getUserManager();
        User dead = users.getUser(victim);
        User attacker = killer == null || killer.equals(victim) ? null : users.getUser(killer);
        Guild killerGuild = guild(killer, attacker);
        Guild victimGuild = guild(victim, dead);
        if (sameGuild(killerGuild, victimGuild)) {
            boolean reveal = canSeeIdentity(killer, victim, displayTag(victimGuild), dead);
            plugin.getCombatTitle().show(killer, Messages.text("combat-ranking.you-killed"),
                    reveal ? displayTag(victimGuild) : "???", reveal ? victim.getName() : GuildIncognito.alias(victim.getUniqueId()),
                    "", NamedTextColor.GREEN, true, true);
            return CompletableFuture.completedFuture(null);
        }
        boolean ranked = dead != null && attacker != null
                && !users.isTransferPending(victim) && !users.isTransferPending(killer);
        Standing previousKiller = ranked ? new Standing(killer, attacker) : null;
        Standing previousVictim = ranked ? new Standing(victim, dead) : null;
        int gain = ranked ? Rating.award(previousKiller.points(), previousVictim.points()) : 0;
        int lost = ranked ? Rating.loss(previousKiller.points(), previousVictim.points()) : 0;
        if (dead != null && !users.isTransferPending(victim)) {
            dead.setDeaths(Rating.increment(dead.getDeaths()));
            dead.setKillstreak(0);
            dead.setRating(dead.getRating() - lost);
        }
        if (attacker != null && !users.isTransferPending(killer)) {
            attacker.setKills(Rating.increment(attacker.getKills()));
            attacker.setKillstreak(Math.min(Rating.MAX, attacker.getKillstreak() + 1));
            attacker.setRating(attacker.getRating() + gain);
        }
        var victimSaved = dead != null && !users.isTransferPending(victim)
                ? users.saveCombatStats(victim, dead) : CompletableFuture.<Void>completedFuture(null);
        var killerSaved = attacker != null && !users.isTransferPending(killer)
                ? users.saveCombatStats(killer, attacker) : CompletableFuture.<Void>completedFuture(null);
        if (!ranked) return victimSaved;
        Standing afterKiller = new Standing(killer, attacker);
        Standing afterVictim = new Standing(victim, dead);
        String victimTag = displayTag(victimGuild);
        boolean reveal = canSeeIdentity(killer, victim, victimTag, dead);
        CompletableFuture.allOf(victimSaved, killerSaved).whenComplete((unused, error) -> {
            if (error != null) {
                BukkitTaskScheduler.execute(plugin, () -> {
                    if (active(killer)) killer.sendActionBar(Component.text(Messages.text("combat-ranking.nie-udalo-sie-potwierdzic-zapisu-rankingu"), NamedTextColor.RED));
                });
                return;
            }
            BukkitTaskScheduler.execute(plugin, () -> {
                plugin.getGuildManager().creditPvpRating(killerGuild, afterKiller.id(), victimGuild, afterVictim.id(), gain)
                        .whenComplete((credited, guildError) -> {
                            if (guildError != null) plugin.getLogger().warning("Could not credit guild PvP: " + guildError.getMessage());
                        });
            });
            positions(previousKiller, previousVictim, afterKiller, afterVictim)
                    .whenComplete((position, lookupError) -> BukkitTaskScheduler.execute(plugin, () -> {
                        if (active(killer) && !users.isTransferPending(killer)) {
                             animate(killer, reveal ? victimTag : "???",
                                     reveal ? afterVictim.name() : GuildIncognito.alias(afterVictim.id()), gain,
                                    lookupError == null ? position : null);
                        }
                    }));
        });
        return victimSaved;
    }

    private boolean active(Player player) {
        return player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player;
    }

    private CompletableFuture<NetworkRanking.Movement> positions(Standing before, Standing oldVictim, Standing after, Standing newVictim) {
        var mongo = plugin.getMongoDBManager();
        return mongo.executeAsync(() -> {
            try (var cursor = mongo.getCollection("users").find().projection(
                    Projections.include("uuid", "name", "rating", "deaths")).maxTime(5, TimeUnit.SECONDS).cursor()) {
                return NetworkRanking.comparePositions(() -> cursor, before.entry(), oldVictim.entry(),
                        after.entry(), newVictim.entry());
            }
        });
    }

    private void animate(Player killer, String tag, String victim, int gain, NetworkRanking.Movement position) {
        int delta = position == null ? 0 : position.before() - position.after();
        String rank = delta > 0 ? "  ↑+" + delta : "";
        plugin.getCombatTitle().show(killer, Messages.text("combat-ranking.you-killed"), tag, victim,
                "• " + Messages.text("combat-ranking.gained-points", gain) + rank, NamedTextColor.GREEN, true, false);
    }

    public DeathNotice deathNotice(Player victim, Player killer, Integer loss) {
        var users = plugin.getUserManager();
        var attacker = users.getUser(killer);
        var dead = users.getUser(victim);
        int dropped = 0;
        var standings = plugin.getCachedRanking();
        if (loss != null && attacker != null && dead != null && standings != null && !users.isTransferPending(killer)) {
            var before = new Standing(victim, dead).entry();
            var opponent = new Standing(killer, attacker).entry();
            var after = new NetworkRanking.Entry(before.id(), before.label(), before.points() - loss,
                    Rating.increment(dead.getDeaths()));
            var opponentAfter = new NetworkRanking.Entry(opponent.id(), opponent.label(),
                    opponent.points() + Rating.award(attacker.getRating(), dead.getRating()), opponent.deaths());
            var movement = standings.estimateMovement(before, opponent, after, opponentAfter);
            dropped = Math.max(0, movement.after() - movement.before());
        }
        Guild killerGuild = guild(killer, attacker);
        String tag = displayTag(killerGuild);
        boolean reveal = canSeeIdentity(victim, killer, tag, attacker);
        return new DeathNotice(reveal ? tag : "???",
                reveal ? killer.getName() : GuildIncognito.alias(killer.getUniqueId()), loss, dropped,
                sameGuild(killerGuild, guild(victim, dead)));
    }

    private boolean canSeeIdentity(Player viewer, Player subject, String tag, User profile) {
        return profile == null || !profile.isIncognito() || GuildIncognito.mayReveal(plugin, viewer, subject.getUniqueId(), tag);
    }

    public String announcementPayload(Player killer, Player victim) {
        var users = plugin.getUserManager();
        return "[KILL]" + displayTag(guild(killer, users.getUser(killer))) + "|" + GuildIncognito.chatIdentity(plugin, killer) + "|"
                + displayTag(guild(victim, users.getUser(victim))) + "|" + GuildIncognito.chatIdentity(plugin, victim);
    }

    public static void broadcastAnnouncement(SectorPlugin plugin, String payload) {
        String[] parts = payload.split("\\|", -1);
        if (parts.length != 4 || !parts[0].matches("[\\p{L}\\p{N}_-]{0,32}")
                || !parts[2].matches("[\\p{L}\\p{N}_-]{0,32}")
                || !parts[1].matches(GuildIncognito.CHAT_IDENTITY) || !parts[3].matches(GuildIncognito.CHAT_IDENTITY)) return;
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            String ownTag = memberTag(plugin, viewer);
            viewer.sendMessage(Messages.text("combat-ranking.global-kill",
                    display(plugin, viewer, parts[0], parts[1], ownTag), display(plugin, viewer, parts[2], parts[3], ownTag)));
        }
    }

    private Guild guild(Player player, User user) {
        if (player == null || user == null || !user.hasGuild()) return null;
        Guild guild = plugin.getGuildManager().getGuildCached(user.getGuildTag());
        return guild != null && guild.roleOf(player.getUniqueId()) != null ? guild : null;
    }

    static String memberTag(SectorPlugin plugin, Player player) {
        User profile = plugin.getUserManager().getUser(player);
        Guild guild = profile == null ? null : plugin.getGuildManager().getGuildCached(profile.getGuildTag());
        return guild != null && guild.roleOf(player.getUniqueId()) != null ? displayTag(guild) : "";
    }

    static String display(SectorPlugin plugin, Player viewer, String tag, String nick, String ownTag) {
        int separator = nick.indexOf('~');
        if (separator >= 0) {
            try {
                UUID subject = UUID.fromString(nick.substring(separator + 1));
                if (!GuildIncognito.mayReveal(plugin, viewer, subject, tag))
                    return "§7[???] §f" + GuildIncognito.alias(subject);
                nick = nick.substring(0, separator);
            } catch (IllegalArgumentException invalid) { return "§7[???]"; }
        }
        if (tag.isBlank()) return "§c" + nick;
        return (tag.equalsIgnoreCase(ownTag) ? "§a[" + tag + "] " : "§6[" + tag + "] §c") + nick;
    }

    private static boolean sameGuild(Guild first, Guild second) {
        return first != null && second != null && first.getTag().equalsIgnoreCase(second.getTag());
    }

    private static String displayTag(Guild guild) {
        return guild == null ? "" : guild.getTag().replaceAll("[^\\p{L}\\p{N}_-]", "");
    }
}
