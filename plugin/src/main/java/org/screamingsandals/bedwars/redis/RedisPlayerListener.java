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
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitTask;
import org.screamingsandals.bedwars.Main;
import org.screamingsandals.bedwars.api.game.GameStatus;
import org.screamingsandals.bedwars.game.Game;
import org.spigotmc.event.player.PlayerSpawnLocationEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

/** Accessed only from Bukkit's main thread. A preparation selects a room, it does not reserve a seat. */
final class RedisPlayerListener implements Listener, PluginMessageListener {
    private static final String FAILED = "§c目标游戏已不可用，请从大厅重新加入。";
    private final Main plugin;
    private final RedisSettings settings;
    private boolean stopping;
    private final Map<UUID, Target> pending = new HashMap<>();
    // Bind a consumed preparation to this specific login, not a later session of the same UUID.
    private final Map<Player, Target> loggingIn = new IdentityHashMap<>();

    private static final class Target {
        final Game game;
        final MatchRequest request; // ServerShout invitations have no Redis request.
        final GameStatus status;
        BukkitTask timeout;
        boolean invalid;

        Target(Game game, MatchRequest request) {
            this.game = game;
            this.request = request;
            this.status = game.getStatus();
        }
    }

    RedisPlayerListener(Main plugin, RedisSettings settings) {
        this.plugin = plugin;
        this.settings = settings;
    }

    void stopAccepting() {
        stopping = true;
    }

    boolean isStopping() {
        return stopping;
    }

    String handle(MatchRequest request) {
        if (stopping) return MatchRequest.UNAVAILABLE;
        Game game = request.arena.isEmpty() ? bestRoom(request.mode) : Main.getGame(request.arena);
        if (game == null || !request.mode.equals(settings.modeFor(game))) return MatchRequest.UNAVAILABLE;
        Player player = Bukkit.getPlayer(request.playerId);
        if (player != null && player.isOnline()) {
            if (request.requestId != null && !localRequest(player, request.requestId)) return MatchRequest.UNAVAILABLE;
            if (plugin.getGameOfPlayer(player) == game) return MatchRequest.JOINED;
            if (!canJoin(game)) return MatchRequest.UNAVAILABLE;
            remove(pending, request.playerId);
            return join(player, game) ? MatchRequest.JOINED : MatchRequest.UNAVAILABLE;
        }
        if (!canJoin(game)) return MatchRequest.UNAVAILABLE;
        Target target = new Target(game, request);
        put(pending, request.playerId, target, request.requestId == null ? 60L : 600L);
        return MatchRequest.READY;
    }

    void cancelPreparation(MatchRequest request) {
        Target target = pending.get(request.playerId);
        if (target != null && target.request == request) remove(pending, request.playerId);
    }

    private boolean localRequest(Player player, UUID requestId) {
        Plugin source = Bukkit.getPluginManager().getPlugin("AerJoiner");
        return source != null && source.isEnabled() && player.getMetadata("aerjoiner.match.prepare").stream()
                .anyMatch(value -> value.getOwningPlugin() == source && requestId.toString().equals(value.asString()));
    }

    @Override
    public void onPluginMessageReceived(String channel, Player carrier, byte[] message) {
        ServerInvite invite = ServerInvite.parse(channel, message);
        if (invite == null || stopping) return;
        // The proxy can deliver through any connected player, including the inviter.
        Player player = Bukkit.getPlayer(invite.playerId);
        Target existing = pending.get(invite.playerId);
        if ((existing != null && existing.request != null) || (player != null && loggingIn.containsKey(player))) return;
        Player inviter = Bukkit.getPlayer(invite.inviterId);
        Game game = inviter == null ? null : (Game) plugin.getGameOfPlayer(inviter);
        if (game != null && player != null && plugin.getGameOfPlayer(player) == game) return;
        if (!canJoin(game)) game = bestRoom(null);
        if (game == null) return;
        if (player != null && player.isOnline()) {
            remove(pending, invite.playerId);
            if (!join(player, game)) player.sendMessage(FAILED);
        } else {
            put(pending, invite.playerId, new Target(game, null), 60L);
        }
    }

    void selectRoom(Player player, String name) {
        org.screamingsandals.bedwars.api.game.Game current = plugin.getGameOfPlayer(player);
        if (current != null && current.getStatus() != GameStatus.WAITING) {
            player.sendMessage("§c游戏已经开始，无法切换房间。");
            return;
        }
        Game game = Main.getGame(name);
        if (name.isEmpty() || (game == null && name.equalsIgnoreCase("random"))) game = bestRoom(null);
        if (game != null && game == current) return;
        if (!canJoin(game) || !join(player, game)) player.sendMessage("§c当前没有可加入的目标房间。");
    }

    private Game bestRoom(String mode) {
        List<Game> candidates = new ArrayList<>();
        int highest = 0;
        for (String name : Main.getGameNames()) {
            Game game = Main.getGame(name);
            if (game.getStatus() != GameStatus.WAITING || !canJoin(game)) continue;
            if (mode != null && !mode.equals(settings.modeFor(game))) continue;
            int count = game.countPlayers();
            if (count > highest) {
                candidates.clear();
                highest = count;
            }
            if (count == highest) candidates.add(game);
        }
        return candidates.isEmpty() ? null : candidates.get(ThreadLocalRandom.current().nextInt(candidates.size()));
    }

    boolean canJoin(Game game) {
        if (stopping || RedisMatch.spawn(game) == null) return false;
        if (game.getStatus() == GameStatus.RUNNING) return game.getOriginalOrInheritedSpectatorJoin();
        return game.countPlayers() < game.getMaxPlayers();
    }

    private boolean valid(Target target) {
        return !stopping && !target.invalid && target.game.getStatus() == target.status
                && (target.request == null || target.request.mode.equals(settings.modeFor(target.game))) && canJoin(target.game);
    }

    boolean join(Player player, Game game) {
        if (plugin.getGameOfPlayer(player) == game) return true;
        try {
            // changeGame(null) would first send the player back to the Bungee lobby.
            game.joinToGame(player);
            return plugin.getGameOfPlayer(player) == game && game.getConnectedPlayers().contains(player);
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.WARNING, "Failed to join " + game.getName() + " for " + player.getUniqueId(), ex);
            return false;
        }
    }

    boolean hasTarget(Player player) {
        return loggingIn.containsKey(player) || pending.containsKey(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(PlayerLoginEvent event) {
        if (event.getResult() != PlayerLoginEvent.Result.ALLOWED) return;
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        if (!pending.containsKey(uuid)) return;
        if (Bukkit.getPlayer(uuid) != null) {
            event.disallow(PlayerLoginEvent.Result.KICK_OTHER, "§c旧连接尚未退出，请重新加入。");
            return;
        }
        Target target = remove(pending, uuid);
        if (valid(target)) {
            put(loggingIn, player, target, 1200L);
        } else {
            event.disallow(PlayerLoginEvent.Result.KICK_OTHER, FAILED);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onLoginResult(PlayerLoginEvent event) {
        if (event.getResult() != PlayerLoginEvent.Result.ALLOWED) remove(loggingIn, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(PlayerSpawnLocationEvent event) {
        Target target = loggingIn.get(event.getPlayer());
        if (target == null) {
            if (!hasTarget(event.getPlayer()) && RoomMenu.shouldShow(event.getPlayer()) && Game.isBungeeEnabled()
                    && !Bukkit.getWorlds().isEmpty()) {
                event.setSpawnLocation(Bukkit.getWorlds().get(0).getSpawnLocation());
            }
            return;
        }
        if (!valid(target)) return;
        Location spawn = RedisMatch.spawn(target.game);
        event.setSpawnLocation(spawn.clone());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Target target = remove(loggingIn, player);
        Target late = remove(pending, player.getUniqueId());
        if (target == null) target = late;
        if (target == null) {
            if (!stopping && RoomMenu.shouldShow(player) && !Main.isPlayerInGame(player)) {
                event.setJoinMessage(null);
                if (Game.isBungeeEnabled()) {
                    player.setGameMode(GameMode.SPECTATOR);
                    player.setAllowFlight(true);
                    player.setFlying(true);
                }
                RoomMenu.show(player, this::canJoin);
            }
            return;
        }
        event.setJoinMessage(null);
        if (!valid(target) || !join(player, target.game)) player.kickPlayer(FAILED);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        remove(loggingIn, event.getPlayer());
    }

    private <K> void put(Map<K, Target> entries, K key, Target target, long ticks) {
        remove(entries, key);
        entries.put(key, target);
        target.timeout = Bukkit.getScheduler().runTaskLater(plugin, () -> entries.remove(key, target), ticks);
    }

    private <K> Target remove(Map<K, Target> entries, K key) {
        Target old = entries.remove(key);
        if (old != null) old.timeout.cancel();
        return old;
    }

    // A rebuild can reuse the same Game and return to WAITING before a transfer arrives.
    void invalidate(org.screamingsandals.bedwars.api.game.Game game) {
        for (Target target : pending.values()) {
            if (target.game == game) target.invalid = true;
        }
        for (Target target : loggingIn.values()) {
            if (target.game == game) target.invalid = true;
        }
    }

    void clear() {
        pending.values().forEach(target -> target.timeout.cancel());
        loggingIn.values().forEach(target -> target.timeout.cancel());
        pending.clear();
        loggingIn.clear();
    }
}
