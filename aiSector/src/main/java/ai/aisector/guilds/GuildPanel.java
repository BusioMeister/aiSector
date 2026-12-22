package ai.aisector.guilds;

import ai.aisector.SectorPlugin;
import ai.aisector.user.User;
import ai.aisector.utils.BukkitTaskScheduler;
import ai.aisector.utils.Messages;
import com.mongodb.client.model.Filters;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

final class GuildPanel implements Listener {
    private static final int PAGE_LENGTH = 45;
    private static final int MAX_CUSTOM = 18;
    private final SectorPlugin plugin;
    private final GuildManager guilds;
    private final Map<UUID, NamePrompt> prompts = new ConcurrentHashMap<>();

    private record NamePrompt(Player player, String tag, String generation) {}

    private static final class Menu implements InventoryHolder {
        final UUID viewer;
        final String tag;
        final String generation;
        final Inventory inventory;
        final Map<Integer, BiConsumer<Player, Guild>> actions = new HashMap<>();

        Menu(Player player, Guild guild, String title, int size) {
            viewer = player.getUniqueId();
            tag = guild.getTag();
            generation = guild.getPersistenceGeneration();
            inventory = Bukkit.createInventory(this, size, Component.text(title));
        }

        @Override public Inventory getInventory() { return inventory; }

        void button(int slot, Material icon, String label, BiConsumer<Player, Guild> action, String... lore) {
            inventory.setItem(slot, item(icon, label, lore));
            if (action != null) actions.put(slot, action);
        }

        void permission(int slot, GuildRank.Right right, boolean enabled, BiConsumer<Player, Guild> action) {
            NamedTextColor color = right.planned() ? NamedTextColor.GRAY : enabled ? NamedTextColor.GREEN : NamedTextColor.RED;
            String status = right.planned() ? "guild-panel.planned" : enabled ? "guild-panel.enabled" : "guild-panel.disabled";
            inventory.setItem(slot, item(permissionIcon(right), Component.text(right.label, color),
                    List.of(Component.text(Messages.text(status), color))));
            if (action != null) actions.put(slot, action);
        }
    }

    GuildPanel(SectorPlugin plugin) {
        this.plugin = plugin;
        this.guilds = plugin.getGuildManager();
    }

    void open(Player player, User user) {
        Guild guild = user.hasGuild() ? guilds.getGuild(user.getGuildTag()) : null;
        if (guild == null || !guild.allows(player.getUniqueId(), GuildRank.Right.PANEL)) {
            GuildRegionListener.deny(player);
            return;
        }
        home(player, guild);
    }

    private void home(Player player, Guild guild) {
        Menu menu = new Menu(player, guild, Messages.text("guild-panel.title", guild.getTag()), 27);
        if (mayManage(player, guild)) {
            menu.button(11, Material.PLAYER_HEAD, Messages.text("guild-panel.assign"), (p, g) -> members(p, g, 0));
            menu.button(15, Material.WRITABLE_BOOK, Messages.text("guild-panel.creator"), this::ranks);
        }
        menu.button(22, Material.GRASS_BLOCK, Messages.text("guild-panel.regeneration"),
                (p, g) -> p.sendMessage(Messages.text("guild-panel.planned")));
        player.openInventory(menu.inventory);
    }

    private void alliedGenerators(Player player, Guild guild, BiConsumer<Player, Guild> back) {
        if (!guild.getOwner().equals(player.getUniqueId())) return;
        Menu menu = new Menu(player, guild, Messages.text("guild-panel.allied-generators"), 27);
        menu.permission(11, GuildRank.Right.ALLIED_GENERATOR_HIGH, guild.alliedGeneratorAbove50, (p, g) -> {
            if (!g.getOwner().equals(p.getUniqueId())) return;
            g.alliedGeneratorAbove50 = !g.alliedGeneratorAbove50;
            save(p, g, Set.of(), (viewer, updated) -> alliedGenerators(viewer, updated, back));
        });
        menu.permission(15, GuildRank.Right.ALLIED_GENERATOR_LOW, guild.alliedGeneratorAtOrBelow50, (p, g) -> {
            if (!g.getOwner().equals(p.getUniqueId())) return;
            g.alliedGeneratorAtOrBelow50 = !g.alliedGeneratorAtOrBelow50;
            save(p, g, Set.of(), (viewer, updated) -> alliedGenerators(viewer, updated, back));
        });
        menu.button(22, Material.ARROW, Messages.text("guild-panel.back"), back);
        player.openInventory(menu.inventory);
    }

    private void members(Player player, Guild guild, int page) {
        List<UUID> all = guild.getMembers().stream().sorted().toList();
        int lastPage = Math.max(0, (all.size() - 1) / PAGE_LENGTH);
        int current = Math.clamp(page, 0, lastPage);
        List<UUID> shown = all.subList(current * PAGE_LENGTH, Math.min(all.size(), (current + 1) * PAGE_LENGTH));
        Menu menu = new Menu(player, guild, Messages.text("guild-panel.members", current + 1, lastPage + 1), 54);
        for (int i = 0; i < shown.size(); i++) {
            UUID id = shown.get(i);
            var offline = Bukkit.getOfflinePlayer(id);
            setHead(menu, i, offline, offline.getName(), guild);
            if (!id.equals(guild.getOwner())) menu.actions.put(i, (p, g) -> choose(p, g, id, current));
        }
        if (current > 0) menu.button(45, Material.ARROW, Messages.text("guild-panel.previous"), (p, g) -> members(p, g, current - 1));
        if (current < lastPage) menu.button(53, Material.ARROW, Messages.text("guild-panel.next"), (p, g) -> members(p, g, current + 1));
        menu.button(49, Material.BARRIER, Messages.text("guild-panel.back"), this::home);
        player.openInventory(menu.inventory);
        if (shown.isEmpty()) return;
        plugin.getMongoDBManager().findManyAsync("users", Filters.in("uuid", shown.stream().map(UUID::toString).toList()))
                .thenAccept(profiles -> BukkitTaskScheduler.execute(plugin, () -> {
                    if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu) return;
                    Map<String, String> names = new HashMap<>();
                    for (var profile : profiles) {
                        String name = profile.getString("name");
                        if (name != null) names.put(profile.getString("uuid"), name);
                    }
                    for (int i = 0; i < shown.size(); i++) {
                        UUID id = shown.get(i);
                        String name = names.get(id.toString());
                        if (name != null) setHead(menu, i, Bukkit.getOfflinePlayer(id), name, guild);
                    }
                }));
    }

    private void setHead(Menu menu, int slot, org.bukkit.OfflinePlayer member, String name, Guild guild) {
        UUID id = member.getUniqueId();
        GuildRank rank = guild.rank(id);
        if (rank == null) return;
        ItemStack head = item(Material.PLAYER_HEAD, name == null ? id.toString() : name,
                Messages.text("guild-panel.current-rank", rank.name()));
        SkullMeta meta = (SkullMeta) head.getItemMeta();
        meta.setOwningPlayer(member);
        head.setItemMeta(meta);
        menu.inventory.setItem(slot, head);
    }

    private void choose(Player player, Guild guild, UUID member, int page) {
        if (member.equals(guild.getOwner()) || !guild.getMembers().contains(member)) return;
        Menu menu = new Menu(player, guild, Messages.text("guild-panel.assign"), 36);
        List<GuildRank> options = new ArrayList<>(List.of(guild.configuredRank(GuildRank.MASTER), guild.configuredRank(GuildRank.RECRUIT)));
        if (player.getUniqueId().equals(guild.getOwner())) options.addFirst(guild.configuredRank(GuildRank.DEPUTY));
        guild.customRanks().values().stream().filter(rank -> !rank.isDefault()).forEach(options::add);
        options.removeIf(rank -> !canAssign(player, guild, member, rank));
        for (int i = 0; i < options.size(); i++) {
            GuildRank rank = options.get(i);
            menu.button(i, rank.id().equals(GuildRank.DEPUTY.id()) ? Material.GOLD_INGOT : Material.NAME_TAG, rank.name(), (p, g) -> {
                if (member.equals(g.getOwner()) || !g.getMembers().contains(member)) return;
                GuildRank actual = iRank(g, rank.id());
                if (actual == null || !canAssign(p, g, member, actual)) return;
                Set<UUID> changed = new HashSet<>();
                changed.add(member);
                if (actual.id().equals(GuildRank.DEPUTY.id()) && g.getDeputy() != null) changed.add(g.getDeputy());
                g.assignRank(member, actual);
                save(p, g, changed, (viewer, updated) -> members(viewer, updated, page));
            }, rightsLore(rank));
        }
        menu.button(31, Material.BARRIER, Messages.text("guild-panel.back"), (p, g) -> members(p, g, page));
        player.openInventory(menu.inventory);
    }

    private static GuildRank iRank(Guild guild, String id) {
        return switch (id) {
            case "deputy" -> guild.configuredRank(GuildRank.DEPUTY);
            case "master" -> guild.configuredRank(GuildRank.MASTER);
            case "recruit" -> guild.configuredRank(GuildRank.RECRUIT);
            default -> guild.customRanks().get(id);
        };
    }

    private void ranks(Player player, Guild guild) {
        if (!mayManage(player, guild)) return;
        Menu menu = new Menu(player, guild, Messages.text("guild-panel.creator"), 36);
        int slot = 0;
        List<GuildRank> editable = new ArrayList<>();
        if (player.getUniqueId().equals(guild.getOwner())) {
            editable.addAll(List.of(guild.configuredRank(GuildRank.DEPUTY), guild.configuredRank(GuildRank.MASTER),
                    guild.configuredRank(GuildRank.RECRUIT)));
        }
        guild.customRanks().values().stream().filter(rank -> !rank.isDefault() && canEditRank(player, guild, rank))
                .forEach(editable::add);
        for (GuildRank rank : editable) {
            menu.button(slot++, Material.BOOK, rank.name(), (p, g) -> {
                GuildRank current = iRank(g, rank.id());
                if (current != null && canEditRank(p, g, current))
                    edit(p, g, current, g.customRanks().get(rank.id()));
            }, rightsLore(rank));
        }
        menu.button(30, Material.EMERALD, Messages.text("guild-panel.new"), (p, g) -> {
            if (customCount(g) >= MAX_CUSTOM) {
                p.sendMessage(Messages.text("guild-panel.limit", MAX_CUSTOM));
                return;
            }
            p.closeInventory();
            NamePrompt prompt = new NamePrompt(p, g.getTag(), g.getPersistenceGeneration());
            prompts.put(p.getUniqueId(), prompt);
            Bukkit.getScheduler().runTaskLater(plugin, () -> prompts.remove(p.getUniqueId(), prompt), 600L);
            p.sendMessage(Messages.text("guild-panel.enter-name"));
        });
        menu.button(32, Material.BARRIER, Messages.text("guild-panel.back"), this::home);
        player.openInventory(menu.inventory);
    }

    private void edit(Player player, Guild guild, GuildRank rank, GuildRank original) {
        Menu menu = new Menu(player, guild, Messages.text("guild-panel.edit", rank.name()), 27);
        for (var category : GuildRank.Category.values()) {
            Material icon = switch (category) {
                case GENERATORS -> Material.STONE;
                case SECURITY -> Material.SHIELD;
                case INTERACTION -> Material.CHEST;
                case MANAGEMENT -> Material.WRITABLE_BOOK;
                case TERRITORY -> Material.COMPASS;
                case OBSIDIAN -> Material.OBSIDIAN;
            };
            menu.button(10 + category.ordinal(), icon, category.label,
                    (p, g) -> editCategory(p, g, rank, original, category));
        }
        menu.button(22, Material.EMERALD, Messages.text("guild-panel.save"), (p, g) -> saveRank(p, g, rank, original));
        menu.button(26, Material.BARRIER, Messages.text("guild-panel.back"), this::ranks);
        player.openInventory(menu.inventory);
    }

    private void editCategory(Player player, Guild guild, GuildRank rank, GuildRank original, GuildRank.Category category) {
        Menu menu = new Menu(player, guild, category.label + " • " + rank.name(), 54);
        int slot = 0;
        for (GuildRank.Right right : GuildRank.Right.values()) {
            if (right.category != category) continue;
            if (right == GuildRank.Right.ALLIED_GENERATOR_HIGH || right == GuildRank.Right.ALLIED_GENERATOR_LOW) continue;
            boolean enabled = rank.rights().contains(right);
            menu.permission(slot++, right, enabled,
                    right.planned() ? null : (p, g) -> editCategory(p, g, rank.toggle(right), original, category));
        }
        if (category == GuildRank.Category.GENERATORS && guild.getOwner().equals(player.getUniqueId())) {
            menu.button(53, Material.IRON_CHAIN, Messages.text("guild-panel.allied-generators"),
                    (p, g) -> alliedGenerators(p, g, (viewer, updated) -> editCategory(viewer, updated, rank, original, category)),
                    Messages.text("guild-panel.allied-generators-scope"));
        }
        menu.button(49, Material.ARROW, Messages.text("guild-panel.back"), (p, g) -> edit(p, g, rank, original));
        player.openInventory(menu.inventory);
    }

    private void saveRank(Player p, Guild g, GuildRank rank, GuildRank original) {
        if (!mayManage(p, g)) return;
        boolean owner = p.getUniqueId().equals(g.getOwner());
        if (!owner && (rank.isDefault() || !canEditRank(p, g, rank)
                || original != null && !canEditRank(p, g, original))) {
            GuildRegionListener.deny(p);
            return;
        }
        if (!Objects.equals(g.customRanks().get(rank.id()), original)
                || original == null && !rank.isDefault() && (customCount(g) >= MAX_CUSTOM || g.customRanks().values().stream()
                .anyMatch(existing -> existing.name().equalsIgnoreCase(rank.name())))) {
            p.sendMessage(Messages.text("guild-panel.changed"));
            return;
        }
        g.customRanks().put(rank.id(), rank);
        save(p, g, Set.of(), this::ranks);
    }

    private static long customCount(Guild guild) {
        return guild.customRanks().values().stream().filter(rank -> !rank.isDefault()).count();
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void name(AsyncChatEvent event) {
        Player player = event.getPlayer();
        NamePrompt prompt = prompts.remove(player.getUniqueId());
        if (prompt == null || prompt.player() != player) return;
        event.setCancelled(true);
        String value = PlainTextComponentSerializer.plainText().serialize(event.message()).strip();
        BukkitTaskScheduler.execute(plugin, () -> {
            Guild guild = guilds.getGuild(prompt.tag());
            if (!player.isOnline() || plugin.isShutdownDraining() || !authorized(player, guild, prompt.generation())
                    || !mayManage(player, guild)) return;
            if (value.equalsIgnoreCase("anuluj")) { ranks(player, guild); return; }
            if (!value.matches("[\\p{L}\\p{N} _-]{2,20}") || List.of(GuildRank.LEADER, GuildRank.DEPUTY, GuildRank.MASTER, GuildRank.RECRUIT)
                    .stream().anyMatch(rank -> rank.name().equalsIgnoreCase(value))
                    || guild.customRanks().values().stream().anyMatch(rank -> rank.name().equalsIgnoreCase(value))) {
                player.sendMessage(Messages.text("guild-panel.invalid-name"));
                ranks(player, guild);
                return;
            }
            String id = "r_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            edit(player, guild, new GuildRank(id, value, Set.of()), null);
        });
    }

    @EventHandler public void quit(PlayerQuitEvent event) { prompts.remove(event.getPlayer().getUniqueId()); }

    @EventHandler
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !event.isLeftClick()
                || !menu.viewer.equals(player.getUniqueId())) return;
        var action = menu.actions.get(event.getRawSlot());
        if (action == null) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            Guild guild = guilds.getGuild(menu.tag);
            if (!player.isOnline() || player.getOpenInventory().getTopInventory().getHolder() != menu
                    || plugin.isShutdownDraining() || plugin.isCombatTagged(player) || plugin.getUserManager().isTransferPending(player)) return;
            if (!authorized(player, guild, menu.generation)) { player.closeInventory(); return; }
            if (guilds.isPersistencePending(menu.tag) || guilds.permissionsRefreshing(menu.tag)) {
                player.sendMessage(Messages.text("guild-panel.saving"));
                return;
            }
            action.accept(player, guild);
        });
    }

    @EventHandler
    public void drag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    private static boolean authorized(Player player, Guild guild, String generation) {
        return guild != null && Objects.equals(guild.getPersistenceGeneration(), generation)
                && guild.allows(player.getUniqueId(), GuildRank.Right.PANEL);
    }

    private static boolean mayManage(Player player, Guild guild) {
        return guild.allows(player.getUniqueId(), GuildRank.Right.MANAGE_RANKS);
    }

    private static boolean canEditRank(Player player, Guild guild, GuildRank rank) {
        return mayManage(player, guild) && (player.getUniqueId().equals(guild.getOwner())
                || !rank.rights().contains(GuildRank.Right.MANAGE_RANKS)
                && guild.rank(player.getUniqueId()).rights().containsAll(rank.rights()));
    }

    private static boolean canAssign(Player player, Guild guild, UUID member, GuildRank rank) {
        if (!mayManage(player, guild) || member.equals(guild.getOwner())) return false;
        if (player.getUniqueId().equals(guild.getOwner())) return true;
        GuildRank current = guild.rank(member);
        return !member.equals(player.getUniqueId()) && current != null
                && !current.id().equals(GuildRank.DEPUTY.id()) && !rank.id().equals(GuildRank.DEPUTY.id())
                && canEditRank(player, guild, current) && canEditRank(player, guild, rank);
    }

    private void save(Player player, Guild guild, Set<UUID> changed, BiConsumer<Player, Guild> success) {
        Menu active = player.getOpenInventory().getTopInventory().getHolder() instanceof Menu menu ? menu : null;
        guilds.saveGuild(guild).whenComplete((ignored, error) -> BukkitTaskScheduler.execute(plugin, () -> {
            if (error == null) {
                for (UUID id : changed) {
                    var user = plugin.getUserManager().getUser(id);
                    if (user != null && guild.getTag().equalsIgnoreCase(user.getGuildTag())) user.setGuildRole(guild.roleOf(id));
                }
                plugin.getGuildTagManager().refreshAllOnline();
            }
            if (!player.isOnline()) return;
            player.sendMessage(Messages.text(error == null ? "guild-panel.saved" : "guild-panel.failed"));
            if (error == null && active != null && player.getOpenInventory().getTopInventory().getHolder() == active)
                success.accept(player, guild);
        }));
    }

    private static String[] rightsLore(GuildRank rank) {
        return rank.rights().stream().filter(right -> !right.planned()).sorted().limit(8)
                .map(right -> right.label).toArray(String[]::new);
    }

    private static ItemStack item(Material icon, String title, String... lore) {
        return item(icon, Component.text(title), Arrays.stream(lore)
                .<Component>map(text -> Component.text(text, NamedTextColor.GRAY)).toList());
    }

    private static ItemStack item(Material icon, Component title, List<Component> lore) {
        ItemStack result = new ItemStack(icon);
        var meta = result.getItemMeta();
        meta.displayName(title.decoration(TextDecoration.ITALIC, false));
        meta.lore(lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());
        result.setItemMeta(meta);
        return result;
    }

    private static Material permissionIcon(GuildRank.Right right) {
        return switch (right) {
            case PLACE -> Material.DEEPSLATE_BRICKS;
            case PLACE_HIGH -> Material.STONE_BRICKS;
            case BREAK -> Material.IRON_PICKAXE;
            case BREAK_HIGH -> Material.DIAMOND_PICKAXE;
            case BREAK_EDGE -> Material.COBBLESTONE_WALL;
            case TNT_PLACE, TNT_BREAK -> Material.TNT;
            case TELEPORT -> Material.ENDER_PEARL;
            case LAVA_HIGH, LAVA_LOW -> Material.LAVA_BUCKET;
            case WATER_HIGH, WATER_LOW -> Material.WATER_BUCKET;
            case SWITCH -> Material.LEVER;
            case GRAVEL, GRAVEL_BREAK -> Material.GRAVEL;
            case SAND, SAND_BREAK -> Material.SAND;
            case REDSTONE, REDSTONE_BREAK -> Material.REDSTONE;
            case REDSTONE_BLOCK, REDSTONE_BLOCK_BREAK -> Material.REDSTONE_BLOCK;
            case LAPIS, LAPIS_BREAK -> Material.LAPIS_BLOCK;
            case COAL, COAL_BREAK -> Material.COAL_BLOCK;
            case STRING, STRING_BREAK -> Material.STRING;
            case IGNITE -> Material.FLINT_AND_STEEL;
            case CHEST -> Material.CHEST;
            case FURNACE_OPEN, FURNACE_EDIT, FURNACE_BREAK -> Material.FURNACE;
            case BEACON_PLACE, BEACON_BREAK -> Material.BEACON;
            case DISPENSER -> Material.DISPENSER;
            case HOPPER -> Material.HOPPER;
            case ANVIL -> Material.ANVIL;
            case LOCK_OPEN -> Material.TRAPPED_CHEST;
            case LOCK_CREATE -> Material.OAK_SIGN;
            case GENERATOR_BREAK -> Material.GOLDEN_PICKAXE;
            case GENERATOR_PLACE, GENERATOR_HIGH, GENERATOR_LOW, ALLIED_GENERATOR_HIGH, ALLIED_GENERATOR_LOW -> Material.STONE;
            case TRENCH -> Material.MUD;
            case BOY -> Material.CRYING_OBSIDIAN;
            case SAND_FARMER -> Material.RED_SAND;
            case OBSIDIAN_50, OBSIDIAN_70, OBSIDIAN_90, OBSIDIAN_EDGE, OBSIDIAN_LOW, OBSIDIAN_BREAK_LOW -> Material.OBSIDIAN;
            case INVITE -> Material.PLAYER_HEAD;
            case KICK -> Material.IRON_BOOTS;
            case PANEL -> Material.BOOK;
            case MANAGE_RANKS -> Material.WRITABLE_BOOK;
            case COLLECTIONS -> Material.BUNDLE;
            case STORAGE, STORAGE_CONFIGURE -> Material.BARREL;
            case LOGBLOCK -> Material.WRITTEN_BOOK;
            case SET_HOME -> Material.LODESTONE;
            case HOME -> Material.RED_BED;
            case PVP -> Material.IRON_SWORD;
            case PVP_ALLIES -> Material.GOLDEN_SWORD;
            case ALLY_CHAT -> Material.PAPER;
            case ANNOUNCE -> Material.BELL;
            case ALLIANCE -> Material.WHITE_BANNER;
            case INCOGNITO_SEE -> Material.SPYGLASS;
            case WAYPOINT -> Material.COMPASS;
            case REGENERATE -> Material.GRASS_BLOCK;
        };
    }
}
