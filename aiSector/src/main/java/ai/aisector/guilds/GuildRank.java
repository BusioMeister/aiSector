package ai.aisector.guilds;

import java.util.Set;
import java.util.Map;

import static ai.aisector.guilds.GuildRank.Right.*;

public record GuildRank(String id, String name, Set<Right> rights) {
    enum Category {
        GENERATORS("Generatory"), SECURITY("Bezpieczeństwo"), INTERACTION("Interakcje"),
        MANAGEMENT("Zarządzanie"), TERRITORY("Terytorium"), OBSIDIAN("Obsydian");
        final String label;
        Category(String label) { this.label = label; }
    }

    public enum Right {
        PLACE(Category.SECURITY, "Budowanie na Y50 i niżej"), PLACE_HIGH(Category.SECURITY, "Budowanie powyżej Y50"),
        BREAK(Category.SECURITY, "Niszczenie na Y50 i niżej"), BREAK_HIGH(Category.SECURITY, "Niszczenie powyżej Y50"),
        BREAK_EDGE(Category.SECURITY, "Niszczenie w strefie 91–100%"),
        TNT_PLACE(Category.SECURITY, "Stawianie TNT"), TNT_BREAK(Category.SECURITY, "Niszczenie TNT"),
        TELEPORT(Category.SECURITY, "Teleportacja na teren gildii"),
        LAVA_HIGH(Category.SECURITY, "Wylewanie lawy powyżej Y50"), LAVA_LOW(Category.SECURITY, "Wylewanie lawy na Y50 i niżej"),
        WATER_HIGH(Category.SECURITY, "Wylewanie wody powyżej Y50"), WATER_LOW(Category.SECURITY, "Wylewanie wody na Y50 i niżej"),
        SWITCH(Category.SECURITY, "Przyciski, dźwignie, płytki, drzwi i furtki"),
        GRAVEL(Category.SECURITY, "Stawianie żwiru"), GRAVEL_BREAK(Category.SECURITY, "Niszczenie żwiru"),
        SAND(Category.SECURITY, "Stawianie piasku"), SAND_BREAK(Category.SECURITY, "Niszczenie piasku"),
        REDSTONE(Category.SECURITY, "Stawianie mechanizmów redstone"), REDSTONE_BREAK(Category.SECURITY, "Niszczenie mechanizmów redstone"),
        REDSTONE_BLOCK(Category.SECURITY, "Stawianie bloków redstone"), REDSTONE_BLOCK_BREAK(Category.SECURITY, "Niszczenie bloków redstone"),
        LAPIS(Category.SECURITY, "Stawianie bloków lapisu"), LAPIS_BREAK(Category.SECURITY, "Niszczenie bloków lapisu"),
        COAL(Category.SECURITY, "Stawianie bloków węgla"), COAL_BREAK(Category.SECURITY, "Niszczenie bloków węgla"),
        STRING(Category.SECURITY, "Stawianie nici"), STRING_BREAK(Category.SECURITY, "Niszczenie nici"),
        IGNITE(Category.SECURITY, "Używanie zapalniczki"),
        CHEST(Category.INTERACTION, "Otwieranie skrzynek"), FURNACE_OPEN(Category.INTERACTION, "Otwieranie pieców"),
        FURNACE_EDIT(Category.INTERACTION, "Stawianie pieców"), FURNACE_BREAK(Category.INTERACTION, "Niszczenie pieców"),
        BEACON_PLACE(Category.INTERACTION, "Stawianie beaconów"), BEACON_BREAK(Category.INTERACTION, "Niszczenie beaconów"),
        DISPENSER(Category.INTERACTION, "Interakcja z dozownikami"), HOPPER(Category.INTERACTION, "Interakcja z lejkami"),
        ANVIL(Category.INTERACTION, "Interakcja z kowadłem"),
        LOCK_OPEN(Category.INTERACTION, "Otwieranie cudzych zabezpieczonych skrzynek"),
        LOCK_CREATE(Category.INTERACTION, "Zabezpieczanie skrzynek [LOCK]"),
        GENERATOR_BREAK(Category.GENERATORS, "Demontaż generatorów kamienia"),
        GENERATOR_PLACE(Category.GENERATORS, "Stawianie generatorów kamienia"),
        GENERATOR_HIGH(Category.GENERATORS, "Kopanie na generatorach powyżej Y50"),
        GENERATOR_LOW(Category.GENERATORS, "Kopanie na generatorach na Y50 i niżej"),
        ALLIED_GENERATOR_HIGH(Category.GENERATORS, "Kopanie przez sojuszników powyżej Y50"),
        ALLIED_GENERATOR_LOW(Category.GENERATORS, "Kopanie przez sojuszników na Y50 i niżej"),
        TRENCH(Category.GENERATORS, "Kopacz fosy"), BOY(Category.GENERATORS, "BoyFarmer"), SAND_FARMER(Category.GENERATORS, "SandFarmer"),
        OBSIDIAN_50(Category.OBSIDIAN, "Niszczenie obsydianu: 0–50%"),
        OBSIDIAN_70(Category.OBSIDIAN, "Niszczenie obsydianu: 51–70%"),
        OBSIDIAN_90(Category.OBSIDIAN, "Niszczenie obsydianu: 71–90%"),
        OBSIDIAN_EDGE(Category.OBSIDIAN, "Niszczenie obsydianu: 91–100%"),
        OBSIDIAN_LOW(Category.OBSIDIAN, "Stawianie obsydianu na Y50 i niżej"),
        OBSIDIAN_BREAK_LOW(Category.OBSIDIAN, "Niszczenie obsydianu na Y50 i niżej"),
        INVITE(Category.MANAGEMENT, "Zapraszanie graczy"), KICK(Category.MANAGEMENT, "Wyrzucanie graczy"),
        PANEL(Category.MANAGEMENT, "Korzystanie z panelu gildii"),
        MANAGE_RANKS(Category.MANAGEMENT, "Zmiana uprawnień gildyjnych"),
        COLLECTIONS(Category.MANAGEMENT, "Zarządzanie zbiórkami"),
        STORAGE(Category.MANAGEMENT, "Wypłacanie z magazynu"),
        STORAGE_CONFIGURE(Category.MANAGEMENT, "Zakładanie i zamykanie magazynu"),
        LOGBLOCK(Category.MANAGEMENT, "Odczyt historii bloków"),
        SET_HOME(Category.TERRITORY, "Ustawianie domu gildii"), HOME(Category.TERRITORY, "Używanie domu na terenie gildii"),
        PVP(Category.TERRITORY, "Zmiana PvP w gildii"), PVP_ALLIES(Category.TERRITORY, "Zmiana PvP w sojuszach"),
        ALLY_CHAT(Category.TERRITORY, "Czat sojuszy"), ANNOUNCE(Category.TERRITORY, "Korzystanie z /g alert"),
        ALLIANCE(Category.TERRITORY, "Zarządzanie sojuszami"),
        INCOGNITO_SEE(Category.TERRITORY, "Widzenie nicków członków na incognito"),
        WAYPOINT(Category.TERRITORY, "Korzystanie z /ppa"), REGENERATE(Category.TERRITORY, "Regeneracja gildii");

        final String label;
        final Category category;
        Right(Category category, String label) { this.category = category; this.label = label; }

        boolean planned() { return this == REGENERATE; }
    }

    static final GuildRank LEADER = new GuildRank("leader", "Lider", Set.of(Right.values()));
    static final GuildRank DEPUTY = new GuildRank("deputy", "Vlider",
            java.util.EnumSet.complementOf(java.util.EnumSet.of(Right.MANAGE_RANKS, Right.REGENERATE)));
    static final GuildRank MASTER = new GuildRank("master", "Mistrz", defaults(true));
    static final GuildRank RECRUIT = new GuildRank("recruit", "Rekrut", defaults(false));

    boolean isDefault() { return id.equals(DEPUTY.id) || id.equals(MASTER.id) || id.equals(RECRUIT.id); }

    public GuildRank {
        rights = Set.copyOf(rights);
    }

    static void migrateRights(Set<Right> rights, int version) {
        if (version == 0) {
            if (rights.contains(PLACE)) rights.addAll(Set.of(PLACE_HIGH, TNT_PLACE, GRAVEL, SAND, REDSTONE, REDSTONE_BLOCK,
                    LAPIS, COAL, STRING, FURNACE_EDIT, BEACON_PLACE, OBSIDIAN_LOW, GENERATOR_PLACE,
                    WATER_LOW, WATER_HIGH, LAVA_LOW, LAVA_HIGH));
            if (rights.contains(BREAK)) rights.addAll(Set.of(BREAK_HIGH, BREAK_EDGE, TNT_BREAK, GRAVEL_BREAK, SAND_BREAK,
                    REDSTONE_BREAK, REDSTONE_BLOCK_BREAK, LAPIS_BREAK, COAL_BREAK, STRING_BREAK, FURNACE_BREAK,
                    BEACON_BREAK, OBSIDIAN_BREAK_LOW, OBSIDIAN_50, OBSIDIAN_70, OBSIDIAN_90, OBSIDIAN_EDGE,
                    GENERATOR_BREAK, GENERATOR_HIGH, GENERATOR_LOW));
            if (rights.contains(PVP)) rights.add(PVP_ALLIES);
            rights.addAll(Set.of(TELEPORT, HOME, SWITCH, CHEST, FURNACE_OPEN, DISPENSER, HOPPER, ANVIL, IGNITE,
                    ALLY_CHAT, INCOGNITO_SEE));
        } else if (version == 1) {
            Map.of(GRAVEL, GRAVEL_BREAK, SAND, SAND_BREAK, REDSTONE, REDSTONE_BREAK, REDSTONE_BLOCK, REDSTONE_BLOCK_BREAK,
                    LAPIS, LAPIS_BREAK, COAL, COAL_BREAK, STRING, STRING_BREAK, FURNACE_EDIT, FURNACE_BREAK,
                    OBSIDIAN_LOW, OBSIDIAN_BREAK_LOW).forEach((place, destroy) -> {
                if (rights.contains(place)) rights.add(destroy);
            });
        }
    }

    private static Set<Right> defaults(boolean invite) {
        var rights = java.util.EnumSet.complementOf(java.util.EnumSet.of(Right.INVITE, Right.KICK, Right.PANEL,
                Right.MANAGE_RANKS, Right.COLLECTIONS, Right.STORAGE, Right.STORAGE_CONFIGURE, Right.SET_HOME, Right.PVP,
                Right.PVP_ALLIES, Right.ANNOUNCE, Right.ALLIANCE, Right.REGENERATE, Right.LOGBLOCK,
                Right.ALLIED_GENERATOR_HIGH, Right.ALLIED_GENERATOR_LOW, Right.LOCK_OPEN, Right.TRENCH, Right.BOY, Right.SAND_FARMER));
        if (invite) rights.add(Right.INVITE);
        return rights;
    }

    GuildRank toggle(Right right) {
        var result = java.util.EnumSet.noneOf(Right.class);
        result.addAll(rights);
        if (!result.remove(right)) result.add(right);
        return new GuildRank(id, name, result);
    }
}
