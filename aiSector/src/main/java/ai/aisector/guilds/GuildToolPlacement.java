package ai.aisector.guilds;

/** Vertical placement rules shared by the guild terrain tools. */
final class GuildToolPlacement {
    private GuildToolPlacement() {}

    static int firstTargetY(int placedBlockY) {
        return placedBlockY;
    }
}
