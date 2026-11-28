package ai.aisector.guilds;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import static ai.aisector.guilds.GuildRank.Right.*;
import static org.junit.jupiter.api.Assertions.*;

class GuildRankTest {
    @Test
    void migratesLegacyBuildRightsWithoutGrantingManagement() {
        var rights = EnumSet.of(PLACE, PVP);
        GuildRank.migrateRights(rights, 0);
        assertTrue(rights.containsAll(Set.of(PLACE_HIGH, WATER_LOW, TNT_PLACE, OBSIDIAN_LOW, PVP_ALLIES)));
        assertFalse(rights.contains(BREAK_HIGH));
        assertFalse(rights.contains(TNT_BREAK));
        assertFalse(rights.contains(MANAGE_RANKS));
    }

    @Test
    void splitMaterialRightsAreMigratedOnlyOnce() {
        var rights = EnumSet.of(OBSIDIAN_LOW, GRAVEL);
        GuildRank.migrateRights(rights, 1);
        assertTrue(rights.containsAll(Set.of(OBSIDIAN_BREAK_LOW, GRAVEL_BREAK)));
        rights.remove(GRAVEL_BREAK);
        GuildRank.migrateRights(rights, 2);
        assertFalse(rights.contains(GRAVEL_BREAK));
    }

    @Test
    void usesConfiguredBuiltinRightsWithoutChangingLegacyRoleAssignment() {
        UUID owner = UUID.randomUUID(), member = UUID.randomUUID();
        Guild guild = new Guild("TEST", "Test", owner);
        guild.getMembers().addAll(Set.of(owner, member));
        GuildRank master = new GuildRank(GuildRank.MASTER.id(), GuildRank.MASTER.name(), Set.of(PANEL));
        guild.customRanks().put(master.id(), master);

        guild.assignRank(member, master);

        assertEquals("MOD", guild.roleOf(member));
        assertTrue(guild.allows(member, PANEL));
        assertFalse(guild.allows(member, INVITE));
        for (GuildRank.Right right : GuildRank.Right.values()) {
            assertTrue(guild.allows(owner, right), () -> "Leader is missing " + right);
        }
    }

    @Test
    void measuresBandsFromCenterToSquareEdge() {
        var territory = new GuildTerritory("world", -100, 50);
        assertEquals(50, territory.percent(-85, 65));
        assertEquals(70, territory.percent(-121, 50));
        assertEquals(90, territory.percent(-100, 23));
        assertEquals(94, territory.percent(-72, 75));
        assertEquals(100, territory.percent(-130, 80));
    }
}
