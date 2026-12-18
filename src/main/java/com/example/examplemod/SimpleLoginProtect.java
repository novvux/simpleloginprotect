package com.example.examplemod;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;

// The value here should match an entry in the META-INF/neoforge.mods.toml file
@Mod(SimpleLoginProtect.MODID)
public class SimpleLoginProtect {
    // Define mod id in a common place for everything to reference
    public static final String MODID = "simpleloginprotect";
    // Directly reference a slf4j logger
    public static final Logger LOGGER = LogUtils.getLogger();

    // The constructor for the mod class is the first code that is run when your mod is loaded.
    // FML will recognize some parameter types like IEventBus or ModContainer and pass them in automatically.
    //
    // The actual protection logic lives in {@link LoginProtectionHandler}, which is
    // automatically registered on the game event bus via @EventBusSubscriber.
    public SimpleLoginProtect(IEventBus modEventBus, ModContainer modContainer) {
        // Register our mod's ModConfigSpec so that FML can create and load the config file for us
        modContainer.registerConfig(ModConfig.Type.COMMON, Config.SPEC);

        LOGGER.info("Simple Login Protect loaded: players are immune to damage until they move");
    }
}
