package com.example.examplemod.mixin;

import com.example.examplemod.LoginProtectionHandler;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundTeleportToEntityPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerMixin {

    private static boolean simpleloginprotect$mixinActiveLogged;

    @Shadow
    public ServerPlayer player;

    /**
     * Position the server asked the client to move to via a teleport, while the
     * client has not confirmed it yet. Non-null exactly while the client's move
     * packets are confirmations of a server-forced teleport rather than
     * voluntary movement.
     */
    @Shadow
    private net.minecraft.world.phys.Vec3 awaitingPositionFromClient;

    /**
     * The login protection ends only when the client itself reports movement,
     * i.e. sends a {@link ServerboundMovePlayerPacket} carrying a position.
     * Rotation-only and status-only packets do not count.
     *
     * Server-forced teleports (spawn placement, dimension changes, /tp) are
     * confirmed through the same packet type, but while a teleport is still
     * pending ({@code awaitingPositionFromClient != null}) those packets are
     * just the client syncing to the teleported position, so the handler must
     * not treat them as voluntary movement.
     */
    @Inject(method = "handleMovePlayer", at = @At("HEAD"))
    private void simpleloginprotect$onClientMove(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        if (!simpleloginprotect$mixinActiveLogged) {
            simpleloginprotect$mixinActiveLogged = true;
            com.example.examplemod.SimpleLoginProtect.LOGGER
                    .info("[SLP] ServerGamePacketListenerMixin applied to handleMovePlayer and receiving packets");
        }
        if (!packet.hasPosition() || !LoginProtectionHandler.isProtected(this.player)) {
            return;
        }

        LoginProtectionHandler.onClientMovePacket(
                this.player,
                packet.getX(this.player.getX()),
                packet.getY(this.player.getY()),
                packet.getZ(this.player.getZ()),
                this.awaitingPositionFromClient != null);
    }

    /**
     * The spectator menu teleport ({@code ServerboundTeleportToEntityPacket},
     * middle-click in the spectator menu) moves the player server-side through
     * {@code handleTeleportToEntityPacket} without any move packet, which
     * bypasses {@code handleMovePlayer} entirely. A protected player could
     * scout the world through it while the protection stays on.
     *
     * Teleporting is touching the controls, so it ends the protection; the
     * packet is then dropped, so vanilla never performs the teleport (the
     * player is no longer a spectator and stays at the login position).
     */
    @Inject(method = "handleTeleportToEntityPacket", at = @At("HEAD"), cancellable = true)
    private void simpleloginprotect$onSpectatorTeleport(ServerboundTeleportToEntityPacket packet, CallbackInfo ci) {
        if (LoginProtectionHandler.isProtected(this.player)) {
            LoginProtectionHandler.onSpectatorTeleportPacket(this.player);
            ci.cancel();
        }
    }
}
