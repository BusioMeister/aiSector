package ai.aisector.guilds;

import ai.aisector.utils.Messages;

import ai.aisector.SectorPlugin;
import ai.aisector.generators.GeneratorItems;
import ai.aisector.generators.GeneratorType;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;

import static ai.aisector.guilds.GuildRank.Right.*;

public class GuildRegionListener implements Listener {

    private final GuildManager guildManager;
    private final SectorPlugin plugin;

    public GuildRegionListener(SectorPlugin plugin) {
        this.plugin = plugin;
        this.guildManager = plugin.getGuildManager();
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (!guildDataReady(e.getPlayer())) {
            e.setCancelled(true);
            return;
        }
        var blocks = e instanceof org.bukkit.event.block.BlockMultiPlaceEvent multi
                ? multi.getReplacedBlockStates().stream().map(org.bukkit.block.BlockState::getBlock).toList()
                : java.util.List.of(e.getBlock());
        String generator = e.getItemInHand().hasItemMeta() ? e.getItemInHand().getItemMeta().getPersistentDataContainer()
                .get(GeneratorItems.genKey(plugin), PersistentDataType.STRING) : null;
        boolean stone = "STONE".equalsIgnoreCase(generator);
        if (stone && !contains(guildManager.getGuildByMember(e.getPlayer().getUniqueId()), e.getBlock().getLocation())) {
            e.setCancelled(true);
            deny(e.getPlayer());
            return;
        }
        if (blocks.stream().anyMatch(block -> !allowsBlock(e.getPlayer(), block, block.getType(), true, stone))) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(Messages.text("guild-region-listener.nie-mozesz-budowac-na-terenie-tej-gildii"));
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (!guildDataReady(e.getPlayer())) {
            e.setCancelled(true);
            return;
        }
        if (!allowsBlock(e.getPlayer(), e.getBlock(), e.getBlock().getType(), false,
                plugin.getGeneratorManager().getType(e.getBlock().getLocation()) == GeneratorType.STONE)) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(Messages.text("guild-region-listener.nie-mozesz-niszczyc-na-terenie-tej-gildii"));
        }
    }

    boolean allowsBlock(Player player, Block block, Material material, boolean place, boolean generator) {
        return guildManager.getAllGuilds().stream().filter(guild -> contains(guild, block.getLocation())).allMatch(guild -> {
            if (!ready(guild)) return false;
            boolean high = block.getY() > 50;
            int percent = guild.territory().percent(block.getX(), block.getZ());
            boolean edgeAllowed = percent <= 90 || guild.allows(player.getUniqueId(), BREAK_EDGE);
            if (generator) {
                if (place) return guild.allows(player.getUniqueId(), GENERATOR_PLACE);
                boolean dismantle = player.getInventory().getItemInMainHand().getType() == Material.GOLDEN_PICKAXE;
                return dismantle ? edgeAllowed && guild.allows(player.getUniqueId(), GENERATOR_BREAK)
                        : canMineGenerator(player, guild, high);
            }
            if (!place && !edgeAllowed) return false;
            var general = place ? high ? PLACE_HIGH : PLACE : high ? BREAK_HIGH : BREAK;
            if (!guild.allows(player.getUniqueId(), general)) return false;
            var special = switch (material) {
                case TNT -> place ? TNT_PLACE : TNT_BREAK;
                case FURNACE, BLAST_FURNACE, SMOKER -> place ? FURNACE_EDIT : FURNACE_BREAK;
                case BEACON -> place ? BEACON_PLACE : BEACON_BREAK;
                case GRAVEL -> place ? GRAVEL : GRAVEL_BREAK;
                case SAND, RED_SAND -> place ? SAND : SAND_BREAK;
                case REDSTONE_BLOCK -> place ? REDSTONE_BLOCK : REDSTONE_BLOCK_BREAK;
                case REDSTONE_WIRE, REDSTONE_TORCH, REDSTONE_WALL_TORCH, REPEATER, COMPARATOR, OBSERVER,
                     PISTON, STICKY_PISTON, DISPENSER, DROPPER, HOPPER, TARGET, TRIPWIRE_HOOK, DAYLIGHT_DETECTOR,
                     SCULK_SENSOR, CALIBRATED_SCULK_SENSOR, COPPER_BULB, EXPOSED_COPPER_BULB, WEATHERED_COPPER_BULB,
                     OXIDIZED_COPPER_BULB, WAXED_COPPER_BULB, WAXED_EXPOSED_COPPER_BULB,
                     WAXED_WEATHERED_COPPER_BULB, WAXED_OXIDIZED_COPPER_BULB -> place ? REDSTONE : REDSTONE_BREAK;
                case LAPIS_BLOCK -> place ? LAPIS : LAPIS_BREAK;
                case COAL_BLOCK -> place ? COAL : COAL_BREAK;
                case TRIPWIRE -> place ? STRING : STRING_BREAK;
                case OBSIDIAN, CRYING_OBSIDIAN -> place ? high ? null : OBSIDIAN_LOW
                        : percent <= 50 ? OBSIDIAN_50 : percent <= 70 ? OBSIDIAN_70 : percent <= 90 ? OBSIDIAN_90 : OBSIDIAN_EDGE;
                default -> null;
            };
            return (special == null || guild.allows(player.getUniqueId(), special))
                    && (place || high || material != Material.OBSIDIAN && material != Material.CRYING_OBSIDIAN
                    || guild.allows(player.getUniqueId(), OBSIDIAN_BREAK_LOW));
        });
    }

    private boolean canMineGenerator(Player player, Guild guild, boolean high) {
        var id = player.getUniqueId();
        if (guild.getMembers().contains(id)) return guild.allows(id, high ? GENERATOR_HIGH : GENERATOR_LOW);
        Guild ally = guildManager.getGuildByMember(id);
        if (ally == null || !ready(ally) || !GuildManager.containsTag(ally.getAlliedGuilds(), guild.getTag())
                || !GuildManager.containsTag(guild.getAlliedGuilds(), ally.getTag())) return false;
        return high ? guild.alliedGeneratorAbove50 : guild.alliedGeneratorAtOrBelow50;
    }

    private boolean guildDataReady(Player player) {
        if (guildManager.isReady()) return true;
        player.sendMessage(Messages.text("guild-region-listener.dane-gildii-sa-ladowane-sprobuj-ponownie-za"));
        return false;
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucketEmpty(org.bukkit.event.player.PlayerBucketEmptyEvent event) {
        Location loc = event.getBlock().getLocation();
        boolean high = loc.getBlockY() > 50;
        var right = switch (event.getBucket()) {
            case LAVA_BUCKET -> high ? LAVA_HIGH : LAVA_LOW;
            case WATER_BUCKET, COD_BUCKET, SALMON_BUCKET, PUFFERFISH_BUCKET, TROPICAL_FISH_BUCKET, AXOLOTL_BUCKET, TADPOLE_BUCKET ->
                    high ? WATER_HIGH : WATER_LOW;
            default -> high ? PLACE_HIGH : PLACE;
        };
        if (!guildDataReady(event.getPlayer()) || !allows(event.getPlayer(), loc, right))
            event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucketFill(org.bukkit.event.player.PlayerBucketFillEvent event) {
        if (!guildDataReady(event.getPlayer()) || !allows(event.getPlayer(), event.getBlock().getLocation(),
                event.getBlock().getY() > 50 ? BREAK_HIGH : BREAK))
            event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player) || event.getInventory().getLocation() == null) return;
        if (GuildStorage.isManaged(event.getInventory(), plugin)) return;
        Location loc = event.getInventory().getLocation();
        var right = switch (event.getInventory().getType()) {
            case CHEST, BARREL, SHULKER_BOX, ENDER_CHEST -> CHEST;
            case FURNACE, BLAST_FURNACE, SMOKER -> FURNACE_OPEN;
            case DISPENSER, DROPPER -> DISPENSER;
            case HOPPER -> HOPPER;
            case ANVIL -> ANVIL;
            default -> null;
        };
        if (right != null && !allows(player, loc, right)) {
            event.setCancelled(true);
            deny(player);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block == null) return;
        Material type = block.getType();
        if (event.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK && Tag.ANVIL.isTagged(type)
                && !allows(event.getPlayer(), block.getLocation(), ANVIL)) {
            event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        }
        if (event.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK && event.getItem() != null
                && (event.getItem().getType() == Material.FLINT_AND_STEEL || event.getItem().getType() == Material.FIRE_CHARGE)
                && (!allows(event.getPlayer(), block.getLocation(), IGNITE)
                || !allows(event.getPlayer(), block.getRelative(event.getBlockFace()).getLocation(), IGNITE))) {
            event.setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        }
        if ((Tag.BUTTONS.isTagged(type) || Tag.DOORS.isTagged(type) || Tag.TRAPDOORS.isTagged(type)
                || Tag.FENCE_GATES.isTagged(type) || Tag.PRESSURE_PLATES.isTagged(type) || type == Material.LEVER
                || type == Material.TRIPWIRE) && !allows(event.getPlayer(), block.getLocation(), SWITCH)) {
            event.setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
            if (event.getAction() == org.bukkit.event.block.Action.PHYSICAL) event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent event) {
        if (event.getPlayer() != null && !allows(event.getPlayer(), event.getBlock().getLocation(), IGNITE)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        // Explicit network destinations are checked before joining. Internal seam and saved-position
        // restoration are movement/recovery and must remain possible for visitors in the cuboid.
        if (event.getTo() != null && !plugin.getUserManager().isArriving(event.getPlayer())
                && !allows(event.getPlayer(), event.getTo(), TELEPORT)) {
            event.setCancelled(true);
            deny(event.getPlayer());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onEntityExplosion(org.bukkit.event.entity.EntityExplodeEvent event) {
        event.blockList().removeIf(block -> protectedBlock(block.getLocation()));
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockExplosion(org.bukkit.event.block.BlockExplodeEvent event) {
        event.blockList().removeIf(block -> protectedBlock(block.getLocation()));
    }

    @EventHandler(ignoreCancelled = true)
    public void onPistonExtend(org.bukkit.event.block.BlockPistonExtendEvent event) {
        if (crossesTerritory(event.getBlock(), event.getBlocks(), event.getDirection())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPistonRetract(org.bukkit.event.block.BlockPistonRetractEvent event) {
        if (crossesTerritory(event.getBlock(), event.getBlocks(), event.getDirection())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onLiquidFlow(org.bukkit.event.block.BlockFromToEvent event) {
        if (!guildManager.isReady() || !sameTerritories(event.getBlock(), event.getToBlock())) event.setCancelled(true);
    }

    private boolean crossesTerritory(org.bukkit.block.Block piston, java.util.List<org.bukkit.block.Block> blocks,
                                     org.bukkit.block.BlockFace direction) {
        if (!guildManager.isReady() || !sameTerritories(piston, piston.getRelative(direction))) return true;
        return blocks.stream().anyMatch(b -> !sameTerritories(piston, b) || !sameTerritories(b, b.getRelative(direction)));
    }

    private boolean sameTerritories(org.bukkit.block.Block first, org.bukkit.block.Block second) {
        Location a = first.getLocation(), b = second.getLocation();
        return guildManager.getAllGuilds().stream().noneMatch(guild -> contains(guild, a) != contains(guild, b));
    }

    private boolean protectedBlock(Location loc) {
        return !guildManager.isReady() || guildManager.getAllGuilds().stream().anyMatch(guild -> contains(guild, loc));
    }

    boolean allows(Player player, Location loc, GuildRank.Right right) {
        return guildManager.isReady() && guildManager.getAllGuilds().stream().filter(guild -> contains(guild, loc))
                .allMatch(guild -> ready(guild) && guild.allows(player.getUniqueId(), right));
    }

    boolean ready(Guild guild) {
        return !guildManager.isPersistencePending(guild.getTag()) && !guildManager.permissionsRefreshing(guild.getTag());
    }

    static void deny(Player player) { player.sendMessage(Messages.text("guild-panel.permission-denied")); }

    static boolean contains(Guild guild, Location loc) {
        World w = loc.getWorld();
        return w != null && guild != null && guild.territory() != null && guild.territory().contains(w.getName(), loc.getBlockX(), loc.getBlockZ());
    }
}
