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
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;
import org.screamingsandals.bedwars.Main;
import org.screamingsandals.bedwars.api.game.GameStatus;
import org.screamingsandals.bedwars.game.Game;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

/** Manual room selection belongs to the same backend that admits matched players. */
public final class RoomSelection implements Listener, PluginMessageListener {
    private final Main plugin;
    private final RoomSettings settings;
    private final Map<Player, BukkitTask> lobbies = new HashMap<>();
    // Only MOTD transfers lack a Redis target. Any legacy notification expires with this connection attempt.
    private final Map<UUID, Long> legacyTransfers = new HashMap<>();

    public RoomSelection(Main plugin) {
        this.plugin = plugin;
        settings = new RoomSettings(plugin);
        RoomCommand command = new RoomCommand(this, settings);
        plugin.getCommand("sbwjoin").setExecutor(command);
        plugin.getCommand("sbwjoin").setTabCompleter(command);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (plugin.getRedisMatch() == null && Game.isBungeeEnabled()) {
            Bukkit.getMessenger().registerIncomingPluginChannel(plugin, "BungeeCord", this);
        }
    }

    public boolean allowed(CommandSender sender) {
        return settings.enabled() && settings.allowed(sender);
    }

    private boolean busy(Player player) {
        RedisMatch match = plugin.getRedisMatch();
        return (match != null && (match.hasTarget(player) || match.isStopping()))
                || player.hasMetadata("matchhandler.bedwars.game") || RoomTeleportListener.isPatrolling(player);
    }

    boolean manual(Player player) {
        return allowed(player) && settings.config().getBoolean("lobby.block-auto-join")
                && (settings.admin(player) || Main.getGameNames().size() > 1)
                && !busy(player) && !Main.isPlayerInGame(player);
    }

    Location lobbySpawn(Player player) {
        if (!manual(player)) return null;
        Location location = settings.lobby();
        if (location == null && Game.isBungeeEnabled() && !Bukkit.getWorlds().isEmpty()) {
            return Bukkit.getWorlds().get(0).getSpawnLocation();
        }
        return location;
    }

    /** Called before the native one-tick Bungee auto-connect task can be created. */
    public boolean intercept(Player player) {
        if (legacyTransfers.remove(player.getUniqueId()) != null || !manual(player)) return false;
        cancelLobby(player);
        long delay = Math.max(1L, settings.config().getLong("lobby.delay-ticks", 3L));
        lobbies.put(player, Bukkit.getScheduler().runTaskLater(plugin, () -> {
            lobbies.remove(player);
            if (!player.isOnline() || Bukkit.getPlayer(player.getUniqueId()) != player || !manual(player)) return;
            Location location = lobbySpawn(player);
            if (location != null) player.teleport(location);
            openLobby(player);
        }, delay));
        return true;
    }

    private void cancelLobby(Player player) {
        BukkitTask task = lobbies.remove(player);
        if (task != null) task.cancel();
    }

    private void openLobby(Player player) {
        if (settings.config().getBoolean("lobby.spectator-mode")) {
            player.setGameMode(GameMode.SPECTATOR);
            player.setAllowFlight(true);
            player.setFlying(true);
        }
        show(player);
    }

    void returnToLobby(Player player) {
        if (busy(player)) {
            player.sendMessage(settings.message("unavailable"));
            return;
        }
        Location location = settings.lobby();
        if (location == null) {
            player.sendMessage(settings.message("lobby-not-found"));
            return;
        }
        cancelLobby(player);
        if (Main.isPlayerInGame(player)) Main.getPlayerGameProfile(player).leaveToLocalLobby();
        if (!player.teleport(location)) {
            player.sendMessage(settings.message("unavailable"));
            return;
        }
        openLobby(player);
        player.sendMessage(settings.message("teleported-lobby"));
    }

    private boolean available(Player player, Game game) {
        if (RedisMatch.spawn(game) == null) return false;
        if (game.getStatus() == GameStatus.RUNNING) return settings.admin(player) || game.getOriginalOrInheritedSpectatorJoin();
        RedisMatch redis = plugin.getRedisMatch();
        return game.countPlayers() < game.getMaxPlayers() && (redis == null || !redis.reservedForOthers(game, player));
    }

    public boolean show(Player player) {
        if (!allowed(player)) return false;
        cancelLobby(player);
        RoomMenu.show(player, settings, game -> available(player, game));
        return true;
    }

    static Game bestRoom(Predicate<Game> available) {
        List<Game> candidates = new ArrayList<>();
        int highest = 0;
        for (String name : Main.getGameNames()) {
            Game game = Main.getGame(name);
            if (game.getStatus() != GameStatus.WAITING || !available.test(game)) continue;
            int count = game.countPlayers();
            if (count > highest) {
                candidates.clear();
                highest = count;
            }
            if (count == highest) candidates.add(game);
        }
        return candidates.isEmpty() ? null : candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
    }

    public boolean select(Player player, String name) {
        if (!allowed(player)) return false;
        if (busy(player)) {
            player.sendMessage(settings.message("unavailable"));
            return true;
        }
        org.screamingsandals.bedwars.api.game.Game current = plugin.getGameOfPlayer(player);
        if (current != null && current.getStatus() != GameStatus.WAITING && !current.isSpectator(player)) {
            player.sendMessage(settings.message("cannot-switch"));
            return true;
        }
        Game game = Main.getGame(name);
        if (game == null && !name.isEmpty()) {
            for (String candidate : Main.getGameNames()) {
                if (name.equalsIgnoreCase(candidate)) {
                    game = Main.getGame(candidate);
                    break;
                }
            }
        }
        boolean quick = name.isEmpty() || (game == null && name.equalsIgnoreCase("random"));
        if (quick) game = bestRoom(candidate -> available(player, candidate));
        if (game == null) {
            player.sendMessage(settings.message(quick ? "no-quick-game" : "game-not-found").replace("{game}", name));
        } else if (game == current) {
            player.sendMessage(settings.message("already-in-game").replace("{game}", game.getName()));
        } else if (!available(player, game)) {
            player.sendMessage(settings.message(game.getStatus() == GameStatus.WAITING ? "unavailable" : "game-stopped")
                    .replace("{game}", game.getName()));
        } else {
            cancelLobby(player);
            boolean spectator = game.getStatus() == GameStatus.RUNNING;
            if (spectator && !game.getOriginalOrInheritedSpectatorJoin()) {
                // Single staff admission. Never change the arena-wide spectator setting.
                Main.getPlayerGameProfile(player).changeGame(game);
            } else {
                game.joinToGame(player);
            }
            String result = plugin.getGameOfPlayer(player) != game ? "unavailable" : spectator ? "spectating" : "joining";
            player.sendMessage(settings.message(result).replace("{game}", game.getName()));
        }
        return true;
    }

    @Override
    public void onPluginMessageReceived(String channel, Player carrier, byte[] message) {
        if (plugin.getRedisMatch() != null || !settings.enabled()) return;
        UUID id = ServerInvite.legacyMatch(channel, message);
        if (id == null) return;
        Player player = Bukkit.getPlayer(id);
        if (player != null && player.isOnline()) {
            if (lobbies.containsKey(player) && manual(player)) select(player, "");
            return;
        }
        long token = System.nanoTime();
        legacyTransfers.put(id, token);
        Bukkit.getScheduler().runTaskLater(plugin, () -> legacyTransfers.remove(id, token), 300L);
    }

    private boolean filter(Player source, String message, String type) {
        if (!settings.enabled() || message == null) return false;
        String mode = settings.config().getString("join-quit-message." + type, "default").trim();
        if (mode.equalsIgnoreCase("same-world")) {
            if (!RoomTeleportListener.isPatrolling(source)) {
                for (Player viewer : source.getWorld().getPlayers()) {
                    if (viewer != source || type.equals("join")) viewer.sendMessage(message);
                }
            }
            return true;
        }
        return mode.equalsIgnoreCase("none") || mode.equalsIgnoreCase("off") || mode.equalsIgnoreCase("false");
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoinMessage(PlayerJoinEvent event) {
        if (filter(event.getPlayer(), event.getJoinMessage(), "join")) event.setJoinMessage(null);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        cancelLobby(player);
        legacyTransfers.remove(player.getUniqueId());
        if (filter(player, event.getQuitMessage(), "quit")) event.setQuitMessage(null);
    }

    public void close() {
        lobbies.values().forEach(BukkitTask::cancel);
        lobbies.clear();
        legacyTransfers.clear();
        Bukkit.getMessenger().unregisterIncomingPluginChannel(plugin, "BungeeCord", this);
    }
}
