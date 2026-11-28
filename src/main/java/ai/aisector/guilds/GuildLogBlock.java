package ai.aisector.guilds;

import org.bukkit.Location;
import org.bukkit.block.data.BlockData;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** Optional bridge to LogBlock 1.20. aiSector can also run without a SQL server. */
final class GuildLogBlock {
    record Change(Date date, String player, String before, String after) {}

    private final Plugin logBlock;
    private final Class<?> parameters;
    private final Method isReady;
    private final Method isLogged;
    private final Method changes;

    GuildLogBlock(Plugin logBlock) throws ReflectiveOperationException {
        this.logBlock = logBlock;
        var loader = logBlock.getClass().getClassLoader();
        String root = "de.diddiz.LogBlock.";
        parameters = loader.loadClass(root + "QueryParams");
        isReady = logBlock.getClass().getMethod("isCompletelyEnabled");
        isLogged = loader.loadClass(root + "config.Config").getMethod("isLogged", org.bukkit.World.class);
        changes = logBlock.getClass().getMethod("getBlockChanges", parameters);
    }

    boolean available(Location location) throws ReflectiveOperationException {
        return logBlock.isEnabled() && Boolean.TRUE.equals(isReady.invoke(logBlock))
                && Boolean.TRUE.equals(isLogged.invoke(null, location.getWorld()));
    }

    List<Change> lookup(Location location) throws ReflectiveOperationException {
        Object query = parameters.getConstructor(logBlock.getClass()).newInstance(logBlock);
        parameters.getMethod("setLocation", Location.class).invoke(query, location);
        parameters.getField("radius").setInt(query, 0);
        parameters.getField("limit").setInt(query, 8);
        for (String field : List.of("needDate", "needPlayer", "needType")) {
            parameters.getField(field).setBoolean(query, true);
        }
        List<Change> result = new ArrayList<>();
        for (Object row : (List<?>) changes.invoke(logBlock, query)) {
            Class<?> type = row.getClass();
            BlockData before = (BlockData) type.getMethod("getBlockReplaced").invoke(row);
            BlockData after = (BlockData) type.getMethod("getBlockSet").invoke(row);
            result.add(new Change(new Date(type.getField("date").getLong(row)),
                    (String) type.getField("playerName").get(row), before.getMaterial().name(), after.getMaterial().name()));
        }
        return result;
    }
}
