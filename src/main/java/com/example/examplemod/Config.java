package com.example.examplemod;

import net.neoforged.neoforge.common.ModConfigSpec;

// Config for the login protection. This mod is server-side only, so the
// server's values are what matter in multiplayer.
public class Config {
    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    public static final ModConfigSpec.BooleanValue SPECTATOR_LOGIN_PROTECTION = BUILDER
            .comment("When enabled, joining players are put into spectator mode at their spawn position until they move.",
                    "While protected they cannot be damaged, pushed or targeted by mobs, and are invisible to other players.")
            .define("spectatorLoginProtection", true);

    public static final ModConfigSpec.IntValue MAX_PROTECTION_SECONDS = BUILDER
            .comment("Maximum time in seconds a player stays protected after logging in, even if they never move.",
                    "0 means the protection only ends when the player moves (no time limit).")
            .defineInRange("maxProtectionSeconds", 60, 0, Integer.MAX_VALUE);

    public static final ModConfigSpec.BooleanValue NOTIFY_PLAYER = BUILDER
            .comment("Whether to show a chat message to the player while the protection is active and when it ends.")
            .define("notifyPlayer", true);

    static final ModConfigSpec SPEC = BUILDER.build();
}
