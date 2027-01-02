package ua.zentix.almighty.bot;

import com.mojang.authlib.GameProfile;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/**
 * A bot player. The game moves player-controlled vehicles (boat, horse) where the driver is "local"
 * ({@code Entity.isControlledByLocalInstance} to {@code Player.isLocalPlayer}): a real player's client,
 * while the server waits for client coordinates. The bot's client is the server itself, so the bot is "local"
 * ({@link Vehicles#local}) for vehicles driven by rider input ({@code almighty:driven_by_rider}), and the server
 * computes their movement from bot input. Not for other vehicles: mod code behind that check may read client
 * keys absent on the server; these need a mod compatibility driver ({@link VehicleDriver}).
 * Respawn recreates the player with the same class ({@code mixin/PlayerListMixin}).
 */
public final class BotPlayer extends ServerPlayer {
    public BotPlayer(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation info) {
        super(server, level, profile, info);
    }

    /** Those of {@code players} who are people: whom the player slots, the whitelist and the server list are about. */
    public static List<ServerPlayer> people(List<ServerPlayer> players) {
        return players.stream().filter(player -> !(player instanceof BotPlayer)).toList();
    }

    /**
     * Two bots push each other apart only while both rest. The server lets each of two bodies push both, every tick and the more the more
     * bodies there are, which is as strong as a key: bots that met in a doorway held each other there. One on its way steers by its keys, and in
     * the air nothing would stop it once pushed. Who pushes at all is asked before, so a team's own rule ({@code collisionRule}) still holds;
     * people and mobs push and are pushed as ever.
     */
    @Override
    public void push(net.minecraft.world.entity.Entity other) {
        if (!(other instanceof BotPlayer bot) || rests() && bot.rests()) super.push(other);
    }

    /** Without a key that moves it along, on the ground or in water, which soon stop what was pushed. */
    private boolean rests() {
        return xxa == 0 && zza == 0 && (onGround() || isInWater() && isAffectedByFluids());
    }

    @Override
    public boolean isLocalPlayer() {
        return Vehicles.local(this);
    }
    //? if >=26.1 {
    /*// 26.x: the server moves a vehicle whose driver is not client-authoritative (isLocalInstanceAuthoritative).
    @Override
    public boolean isClientAuthoritative() {
        return !Vehicles.local(this);
    }
    *///?}

    /**
     * Marked at each call, on every loader: whether the marker is already there depends on the bot's team, which changes,
     * while NeoForge asks its {@code NameFormat} event once and keeps the answer.
     */
    @Override
    public net.minecraft.network.chat.Component getDisplayName() {
        return BotLabels.displayName(this, super.getDisplayName());
    }
    //? if fabric {
    /*// Fabric has no event for the tab line: the bot marks its own (NeoForge: AlmightyNeoForge).
    @Override
    public net.minecraft.network.chat.Component getTabListDisplayName() {
        net.minecraft.network.chat.Component current = super.getTabListDisplayName();
        net.minecraft.network.chat.Component marked = BotLabels.tabName(this, current);
        return marked != null ? marked : current;
    }
    *///?}
}
