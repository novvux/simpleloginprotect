package com.example.examplemod;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/**
 * Server-side login protection: a joining player is put into spectator mode at
 * their own spawn position until they actually touch the controls.
 *
 * Spectator mode gives all protection natively, verified against vanilla code:
 * <ul>
 *   <li>no physics/collision ({@code Player.tick} sets {@code noPhysics}), so
 *       nothing — not gravity, mobs, pistons or water — can move them,</li>
 *   <li>mob targeting skips spectators ({@code TargetingConditions} checks
 *       {@code canBeSeenByAnyone()}, which is false for spectators),</li>
 *   <li>no damage, and invisible to other players.</li>
 * </ul>
 *
 * The protection ends when the client itself reports movement (see
 * {@code ServerGamePacketListenerMixin}), when it tries the spectator menu
 * teleport (which bypasses move packets entirely), or when the configured
 * timeout expires. The mixin is the single movement detector: if it fails to
 * apply, mixin requirement enforcement makes that a loud startup error rather
 * than a silent failure. Server-forced teleports (spawn placement, /tp,
 * dimension changes) are confirmed through the same packet type and re-baseline
 * the tracked position instead of counting as movement.
 *
 * When the protection ends, the player is snapped back to the exact position
 * they logged in at (undoing any spectator drift or scouting flight) and their
 * previous gamemode is restored. The previous gamemode is also written to the
 * player's persisted NBT so that a server crash while protected cannot leave
 * anyone saved as a spectator.
 */
@EventBusSubscriber(modid = SimpleLoginProtect.MODID)
public final class LoginProtectionHandler {

    /**
     * How far (squared) the reported position must change for it to count as
     * the player touching the controls.
     */
    private static final double MOVE_EPSILON_SQR = 1.0E-4;

    private static final String NBT_PREVIOUS_GAMEMODE = "SimpleLoginProtectPreviousGamemode";

    /**
     * Active protections keyed by player UUID.
     *
     * @param startGameTime    server tick the protection started (for the timeout)
     * @param previousGamemode gamemode to restore when the protection ends
     * @param loginPos         the exact position the player logged in at; the
     *                         snap-back target when the protection ends
     * @param trackedPos       last position reported by the client; {@code null}
     *                         until the first position packet, so the login
     *                         position sync does not count as movement
     */
    private record Protection(long startGameTime, GameType previousGamemode, Vec3 loginPos, Vec3 trackedPos) {

        Protection withTrackedPos(Vec3 newPos) {
            return new Protection(startGameTime, previousGamemode, loginPos, newPos);
        }
    }

    private static final Map<UUID, Protection> PROTECTED = new ConcurrentHashMap<>();

    private LoginProtectionHandler() {
    }

    /**
     * Whether the entity is currently protected. Safe to call from any side;
     * only server players are ever tracked.
     */
    public static boolean isProtected(Entity entity) {
        return entity instanceof ServerPlayer player && PROTECTED.containsKey(player.getUUID());
    }

    /**
     * Called from {@code ServerGamePacketListenerMixin} for every client move
     * packet that carries a position while the player is protected.
     *
     * @param teleportPending true while the packet is a confirmation of a
     *                        server-forced teleport (vanilla
     *                        {@code awaitingPositionFromClient != null})
     */
    public static void onClientMovePacket(ServerPlayer player, double x, double y, double z, boolean teleportPending) {
        UUID id = player.getUUID();
        Protection protection = PROTECTED.get(id);
        if (protection == null) {
            return;
        }

        Vec3 packetPos = new Vec3(x, y, z);

        if (teleportPending) {
            // The client is syncing to a server-forced teleport, not moving
            // itself. Adopt the position as the new tracked position.
            PROTECTED.put(id, protection.withTrackedPos(packetPos));
            return;
        }

        Vec3 trackedPos = protection.trackedPos();
        if (trackedPos == null) {
            // First position packet after login: record the baseline only, so
            // the login position sync itself does not count as movement.
            SimpleLoginProtect.LOGGER.info("[SLP] first move packet for {}, server gamemode {}",
                    player.getGameProfile().getName(), player.gameMode.getGameModeForPlayer());
            PROTECTED.put(id, protection.withTrackedPos(packetPos));
        } else if (trackedPos.distanceToSqr(packetPos) > MOVE_EPSILON_SQR) {
            endProtection(player, "client move packet");
        } else {
            PROTECTED.put(id, protection.withTrackedPos(packetPos));
        }
    }

    /**
     * Called from {@code ServerGamePacketListenerMixin} for the spectator menu
     * teleport ({@code ServerboundTeleportToEntityPacket}). That packet moves
     * the player server-side without any move packet, so without this it would
     * let a protected player scout the world while the protection stays on.
     * Teleporting is touching the controls, so it ends the protection like
     * movement does; the packet itself is dropped before vanilla processes it.
     */
    public static void onSpectatorTeleportPacket(ServerPlayer player) {
        endProtection(player, "spectator teleport packet");
    }

    @SubscribeEvent
    static void onPlayerLoggedIn(PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }

        CompoundTag persisted = player.getPersistentData().getCompound(Player.PERSISTED_NBT_TAG);
        boolean recovering = persisted.contains(NBT_PREVIOUS_GAMEMODE);
        GameType previousGamemode;
        if (recovering) {
            // A previous session ended while this player was protected (e.g. a
            // server crash); restore the gamemode saved in persisted NBT.
            GameType restored = GameType.byNullableId(persisted.getInt(NBT_PREVIOUS_GAMEMODE));
            previousGamemode = restored == null ? GameType.SURVIVAL : restored;
            persisted.remove(NBT_PREVIOUS_GAMEMODE);
            if (persisted.isEmpty()) {
                player.getPersistentData().remove(Player.PERSISTED_NBT_TAG);
            }
            SimpleLoginProtect.LOGGER.info("Recovered previous gamemode {} for {} after an unprotected disconnect",
                    previousGamemode, player.getGameProfile().getName());
        } else {
            previousGamemode = player.gameMode.getGameModeForPlayer();
        }

        if (!Config.SPECTATOR_LOGIN_PROTECTION.get()) {
            if (recovering && player.gameMode.getGameModeForPlayer() != previousGamemode) {
                player.setGameMode(previousGamemode);
            }
            SimpleLoginProtect.LOGGER.info("[SLP] {} skipped: spectatorLoginProtection is disabled", player.getGameProfile().getName());
            return;
        }

        // Players who are already spectator of their own accord (admins etc.)
        // are left alone.
        if (!recovering && previousGamemode == GameType.SPECTATOR) {
            SimpleLoginProtect.LOGGER.info("[SLP] {} skipped: already spectator of their own accord", player.getGameProfile().getName());
            return;
        }

        Vec3 loginPos = player.position();
        PROTECTED.put(player.getUUID(),
                new Protection(player.serverLevel().getGameTime(), previousGamemode, loginPos, null));

        // Persisted NBT survives logout and dimension changes, so even a server
        // crash while protected cannot permanently demote a player.
        persisted.putInt(NBT_PREVIOUS_GAMEMODE, previousGamemode.getId());
        player.getPersistentData().put(Player.PERSISTED_NBT_TAG, persisted);

        boolean changed = player.setGameMode(GameType.SPECTATOR);
        SimpleLoginProtect.LOGGER.info(
                "[SLP] {} engaged: previous gamemode {}, setGameMode(SPECTATOR) returned {}, server gamemode is now {}",
                player.getGameProfile().getName(), previousGamemode, changed, player.gameMode.getGameModeForPlayer());
        if (Config.NOTIFY_PLAYER.get()) {
            player.displayClientMessage(Component.translatable("message.simpleloginprotect.protected"), false);
        }
    }

    @SubscribeEvent
    static void onPlayerLoggedOut(PlayerLoggedOutEvent event) {
        Protection protection = PROTECTED.remove(event.getEntity().getUUID());
        if (protection == null) {
            return;
        }
        if (event.getEntity() instanceof ServerPlayer player) {
            // PlayerLoggedOutEvent fires before PlayerList#remove saves the
            // player data, so this gamemode is what gets persisted. The
            // persisted NBT marker is intentionally kept: if anything still
            // went wrong, the next login recovers from it.
            player.setGameMode(protection.previousGamemode());
        }
    }

    @SubscribeEvent
    static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }

        UUID id = player.getUUID();
        Protection protection = PROTECTED.get(id);
        if (protection == null) {
            return;
        }

        // Expire the protection after the configured timeout, if one is set.
        int maxSeconds = Config.MAX_PROTECTION_SECONDS.get();
        if (maxSeconds > 0
                && player.serverLevel().getGameTime() - protection.startGameTime() >= maxSeconds * 20L) {
            endProtection(player, "timeout");
        }
    }

    /**
     * Backstop for the exact tick the protection transitions off: the player
     * becomes attackable the moment their gamemode is restored, and a mob that
     * is already adjacent could land a hit in that same tick.
     */
    @SubscribeEvent
    static void onIncomingDamage(LivingIncomingDamageEvent event) {
        if (isProtected(event.getEntity())) {
            event.setCanceled(true);
        }
    }

    private static void endProtection(ServerPlayer player, String reason) {
        Protection protection = PROTECTED.remove(player.getUUID());
        if (protection == null) {
            return;
        }

        SimpleLoginProtect.LOGGER.info("[SLP] protection ended for {}: {} (server gamemode before restore: {})",
                player.getGameProfile().getName(), reason, player.gameMode.getGameModeForPlayer());

        // Clear the persisted recovery marker; the gamemode is about to be
        // restored and saved normally.
        CompoundTag persisted = player.getPersistentData().getCompound(Player.PERSISTED_NBT_TAG);
        if (persisted.contains(NBT_PREVIOUS_GAMEMODE)) {
            persisted.remove(NBT_PREVIOUS_GAMEMODE);
            if (persisted.isEmpty()) {
                player.getPersistentData().remove(Player.PERSISTED_NBT_TAG);
            }
        }

        // Snap back to the exact login position so any spectator drift or
        // scouting flight is undone before the player becomes solid again.
        Vec3 loginPos = protection.loginPos();
        if (player.position().distanceToSqr(loginPos) > 1.0E-6) {
            player.teleportTo(player.serverLevel(), loginPos.x, loginPos.y, loginPos.z,
                    player.getYRot(), player.getXRot());
        }

        player.setGameMode(protection.previousGamemode());
        SimpleLoginProtect.LOGGER.info("[SLP] restored gamemode {} for {}, snap-back {}",
                protection.previousGamemode(), player.getGameProfile().getName(),
                player.position().distanceToSqr(protection.loginPos()) > 1.0E-6 ? "applied" : "not needed");
        if (Config.NOTIFY_PLAYER.get()) {
            player.displayClientMessage(Component.translatable("message.simpleloginprotect.expired"), false);
        }
    }
}
