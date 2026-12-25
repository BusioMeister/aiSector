package ai.aisector.sectors;

import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.World;
import org.bukkit.entity.Mob;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.plugin.Plugin;

/** Disables natural and forced mob spawns on the dedicated Spawn backend. */
public final class SpawnMobControl implements Listener {
    public SpawnMobControl(Plugin plugin, SectorManager sectors) {
        if (!sectors.isLockedSpawnBackend()) return;

        for (World world : Bukkit.getWorlds()) {
            world.setGameRule(GameRule.DO_MOB_SPAWNING, false);
            world.setSpawnFlags(false, false);
            world.getEntities().stream()
                    .filter(Mob.class::isInstance)
                    .forEach(entity -> entity.remove());
        }
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void preventMobSpawn(EntitySpawnEvent event) {
        if (event.getEntity() instanceof Mob) event.setCancelled(true);
    }
}
