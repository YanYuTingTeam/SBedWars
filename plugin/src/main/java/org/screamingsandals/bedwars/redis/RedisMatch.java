/*
 * Copyright (C) 2023 ScreamingSandals
 *
 * This file is part of Screaming BedWars.
 *
 * Screaming BedWars is free software: you can redistribute it and/or modify it
 * under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Screaming BedWars is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Screaming BedWars. If not, see <https://www.gnu.org/licenses/>.
 */

package org.screamingsandals.bedwars.redis;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.scheduler.BukkitTask;
import org.screamingsandals.bedwars.Main;
import org.screamingsandals.bedwars.api.events.BedWarsGameDisabledEvent;
import org.screamingsandals.bedwars.api.events.BedWarsGameEnabledEvent;
import org.screamingsandals.bedwars.api.events.BedwarsGameChangedStatusEvent;
import org.screamingsandals.bedwars.api.events.BedwarsGameEndEvent;
import org.screamingsandals.bedwars.api.events.BedwarsGameEndingEvent;
import org.screamingsandals.bedwars.api.events.BedwarsPlayerJoinedEvent;
import org.screamingsandals.bedwars.api.events.BedwarsPlayerLeaveEvent;
import org.screamingsandals.bedwars.api.events.BedwarsPostRebuildingEvent;
import org.screamingsandals.bedwars.api.game.GameStatus;
import org.screamingsandals.bedwars.game.Game;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Takes complete snapshots on the Bukkit thread after SBedWars commits its event changes. */
public final class RedisMatch implements Listener, AutoCloseable {
    private final Main plugin;
    private final RedisSettings settings;
    private final RedisManager redis;
    private final RedisPlayerListener players;
    private final RoomTeleportListener teleports;
    private final Set<String> warned = new HashSet<>();
    private final BukkitTask heartbeat;
    private BukkitTask pendingSync;

    public RedisMatch(Main plugin, ConfigurationSection config) {
        this.plugin = plugin;
        settings = new RedisSettings(config);
        players = new RedisPlayerListener(plugin, settings);
        teleports = new RoomTeleportListener(plugin, players);
        redis = new RedisManager(RedisSettings.createClient(config), plugin.getLogger(), settings.address,
                task -> Bukkit.getScheduler().runTask(plugin, task), () -> sync(true), players::handle, players::cancelPreparation);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getPluginManager().registerEvents(players, plugin);
        Bukkit.getPluginManager().registerEvents(teleports, plugin);
        if (Game.isBungeeEnabled()) {
            Bukkit.getMessenger().registerIncomingPluginChannel(plugin, "BungeeCord", players);
        }
        heartbeat = Bukkit.getScheduler().runTaskTimer(plugin, () -> sync(true), 600L, 600L);
        redis.reconnect();
    }

    public void reconnect() {
        redis.reconnect();
    }

    public boolean hasTarget(Player player) {
        return players.hasTarget(player);
    }

    public boolean shouldSkipAutoJoin(Player player) {
        return players.isStopping() || hasTarget(player) || RoomTeleportListener.isPatrolling(player);
    }

    public boolean reservedForOthers(Game game, Player player) {
        return players.reservedForOthers(game, player.getUniqueId());
    }

    public void autoJoin(Player player) {
        if (player.isOnline() && !Main.isPlayerInGame(player) && !shouldSkipAutoJoin(player)) players.autoJoin(player);
    }

    boolean isStopping() {
        return players.isStopping();
    }

    private static boolean loaded(World world) {
        return world != null && Bukkit.getWorld(world.getUID()) == world;
    }

    static Location spawn(Game game) {
        if (game == null || Main.getGame(game.getName()) != game || game.isPreparing() || !loaded(game.getWorld())) {
            return null;
        }
        Location spawn;
        if (game.getStatus() == GameStatus.WAITING) {
            spawn = game.getLobbySpawn();
        } else if (game.getStatus() == GameStatus.RUNNING) {
            spawn = game.getSpectatorSpawn();
        } else {
            return null;
        }
        try {
            return spawn != null && loaded(spawn.getWorld()) ? spawn : null;
        } catch (IllegalArgumentException unloaded) {
            // Location#getWorld throws when its world has been unloaded on newer servers.
            return null;
        }
    }

    private void sync(boolean refresh) {
        Map<String, Map<String, String>> rooms = new HashMap<>();
        if (players.isStopping()) {
            redis.publish(rooms, refresh);
            return;
        }
        for (String name : Main.getGameNames()) {
            Game game = Main.getGame(name);
            if (spawn(game) == null) continue;
            String mode = settings.modeFor(game);
            if (!MatchRequest.validName(name) || mode.isEmpty()) {
                if (warned.add(name)) {
                    plugin.getLogger().warning("Skipping Redis room " + name + ": check arena name or set redis.mode");
                }
                continue;
            }
            String key = "bedwars:" + mode + ":" + settings.address + ":" + name;
            Map<String, String> fields = new HashMap<>();
            fields.put("playerCount", Integer.toString(game.countPlayers()));
            fields.put("maxPlayers", Integer.toString(game.getMaxPlayers()));
            fields.put("state", game.getStatus().name());
            rooms.put(key, fields);
        }
        redis.publish(rooms, refresh);
    }

    // Start, leave and post-rebuild events all fire before the corresponding fields are updated.
    public void requestSync() {
        if (pendingSync == null && !Main.isDisabling()) {
            pendingSync = Bukkit.getScheduler().runTask(plugin, () -> {
                pendingSync = null;
                sync(false);
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEnabled(BedWarsGameEnabledEvent event) {
        requestSync();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDisabled(BedWarsGameDisabledEvent event) {
        players.invalidate(event.getGame());
        requestSync();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onStatus(BedwarsGameChangedStatusEvent event) {
        requestSync();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEnding(BedwarsGameEndingEvent event) {
        requestSync();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEnd(BedwarsGameEndEvent event) {
        // Bungee schedules a server-wide restart/stop 30 ticks after the arena returns to WAITING.
        ConfigurationSection config = Main.getConfigurator().config;
        if (Game.isBungeeEnabled() && (config.getBoolean("bungee.serverRestart") || config.getBoolean("bungee.serverStop"))) {
            players.stopAccepting();
        }
        requestSync();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRebuilt(BedwarsPostRebuildingEvent event) {
        players.invalidate(event.getGame());
        requestSync();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoined(BedwarsPlayerJoinedEvent event) {
        requestSync();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onLeave(BedwarsPlayerLeaveEvent event) {
        players.left(event.getPlayer(), event.getGame());
        requestSync();
    }

    @Override
    public void close() {
        heartbeat.cancel();
        if (pendingSync != null) pendingSync.cancel();
        Bukkit.getMessenger().unregisterIncomingPluginChannel(plugin, "BungeeCord", players);
        teleports.clear();
        players.clear();
        redis.close();
    }
}
