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

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/** The Bukkit thread owns all admissions from prepare through spawn and actual game entry. */
final class RedisPlayerListener implements Listener, PluginMessageListener {
    private static final String FAILED = "§c目标游戏已不可用，请从大厅重新加入。";
    private static final String FULL = "The server is full!";
    private final Main plugin;
    private final RedisSettings settings;
    private boolean stopping;
    private final MatchSeats<Game> seats = new MatchSeats<>(System::nanoTime);
    private final Map<UUID, Target> targets = new HashMap<>();
    private final Map<UUID, Game> participants = new HashMap<>();

    private enum Source { MATCH, INVITE, FOLLOW, REPORT }

    private static final class Target {
        final Game game;
        final MatchRequest request;
        final GameStatus status;
        final Source source;
        MatchSeats.Seat<Game> seat;
        Player connection;
        BukkitTask timeout;
        boolean invalid;

        Target(Game game, MatchRequest request, Source source) {
            this.game = game;
            this.request = request;
            this.source = source;
            this.status = game.getStatus();
        }

        boolean prepared() {
            return request != null && request.requestId != null;
        }

        boolean participant() {
            return source == Source.MATCH || source == Source.FOLLOW;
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
        UUID id = request.playerId;
        Target previous = targets.get(id);
        if (previous != null && (previous.connection != null || (previous.prepared() && request.requestId == null))) {
            return MatchRequest.UNAVAILABLE;
        }
        Game game = request.arena.isEmpty() ? bestRoom(request.mode) : Main.getGame(request.arena);
        if (game == null || game.getStatus() != GameStatus.WAITING || !request.mode.equals(settings.modeFor(game))
                || RedisMatch.spawn(game) == null) return MatchRequest.UNAVAILABLE;
        Player player = Bukkit.getPlayer(id);
        boolean local = player != null && player.isOnline();
        if (local) {
            if (request.requestId != null && !localRequest(player, request.requestId)) return MatchRequest.UNAVAILABLE;
            if (RoomTeleportListener.isPatrolling(player)) return MatchRequest.UNAVAILABLE;
            if (plugin.getGameOfPlayer(player) == game) {
                participants.put(id, game);
                return request.accepted(true);
            }
        }
        Target target = new Target(game, request, Source.MATCH);
        if (target.prepared()) {
            UUID ticket = request.ticket == null ? id : request.ticket;
            MatchSeats.Seat<Game> old = seats.active(id);
            if (old != null && (old.game != game || !old.ticket.equals(ticket))) return MatchRequest.UNAVAILABLE;
            target.seat = seats.reserve(id, game, ticket, game.countPlayers(), game.getMaxPlayers());
            if (target.seat == null) return MatchRequest.FULL;
        } else if (!canJoin(game, id)) {
            return MatchRequest.UNAVAILABLE;
        }
        if (previous != null) discard(id, previous);
        if (local) {
            try {
                if (!join(player, game)) return MatchRequest.UNAVAILABLE;
                participants.put(id, game);
            } finally {
                seats.release(id, target.seat);
            }
        } else {
            // Keep the expired intent for two minutes after the 30s hold. A delayed Connect must not auto-fill another room.
            remember(id, target, target.prepared() ? 3000L : 60L);
        }
        return request.accepted(local);
    }

    void cancelPreparation(MatchRequest request) {
        Target target = targets.get(request.playerId);
        if (target != null && target.request == request && target.connection == null) discard(request.playerId, target);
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
        UUID id = invite.playerId;
        Target existing = targets.get(id);
        if (existing != null && (existing.request != null || (existing.source == Source.REPORT && !invite.forwarded))) return;
        Player player = Bukkit.getPlayer(id);
        Player inviter = Bukkit.getPlayer(invite.inviterId);
        Game game = inviter == null ? null : (Game) plugin.getGameOfPlayer(inviter);
        // AerParty can send serverinvite before the leader's Bukkit Join, then repeat it on the member's switch.
        boolean follow = false;
        boolean staleLeader = false;
        if (game == null && !invite.forwarded) {
            Target leader = targets.get(invite.inviterId);
            if (leader != null && leader.participant()) {
                game = leader.game;
                follow = true;
                staleLeader = leader.invalid || (leader.seat != null && seats.active(invite.inviterId) != leader.seat);
            }
        } else if (game != null && !invite.forwarded) {
            follow = participants.get(invite.inviterId) == game && !game.isSpectator(inviter);
        }
        if (game != null && player != null && plugin.getGameOfPlayer(player) == game) return;
        if (existing != null && existing.source == Source.FOLLOW && !invite.forwarded) return;
        if (!follow && !invite.forwarded && !canJoin(game, id)) game = bestRoom(null);
        if (game == null) return;
        Target target = new Target(game, null, invite.forwarded ? Source.REPORT : follow ? Source.FOLLOW : Source.INVITE);
        if (staleLeader || (follow && game.getStatus() != GameStatus.WAITING)) target.invalid = true;
        if (existing != null && existing.game == game && existing.source == target.source) return;
        Player connection = existing == null ? null : existing.connection;
        if (existing != null) discard(id, existing);
        if (connection != null) {
            // Replacement between Login and Join must stay bound to the same connection.
            bind(connection, target);
        } else if (player != null && player.isOnline()) {
            if (RoomTeleportListener.isPatrolling(player)) {
                enterPatrol(player, target);
                return;
            }
            if (!enter(player, target)) {
                if (follow) player.kickPlayer(FULL);
                else player.sendMessage(FAILED);
            }
        } else {
            remember(id, target, 60L);
        }
    }

    void autoJoin(Player player) {
        Game game = bestRoom(null);
        if (game == null || !join(player, game)) player.kickPlayer(FULL);
    }

    private Game bestRoom(String mode) {
        return RoomSelection.bestRoom(game -> canJoin(game) && (mode == null || mode.equals(settings.modeFor(game))));
    }

    boolean reservedForOthers(Game game, UUID entrant) {
        return game.getStatus() == GameStatus.WAITING && seats.protects(game, entrant, game.countPlayers(), game.getMaxPlayers());
    }

    boolean canJoin(Game game) {
        return canJoin(game, null);
    }

    private boolean canJoin(Game game, UUID id) {
        if (stopping || RedisMatch.spawn(game) == null) return false;
        if (game.getStatus() == GameStatus.RUNNING) return game.getOriginalOrInheritedSpectatorJoin();
        return game.countPlayers() < game.getMaxPlayers() && !reservedForOthers(game, id);
    }

    private boolean valid(UUID id, Target target) {
        return !target.invalid && target.game.getStatus() == target.status
                && (target.seat == null || seats.active(id) == target.seat)
                && (target.request == null || target.request.mode.equals(settings.modeFor(target.game)))
                && canJoin(target.game, id);
    }

    private boolean enter(Player player, Target target) {
        UUID id = player.getUniqueId();
        if (!valid(id, target) || !join(player, target.game)) return false;
        if (target.participant()) participants.put(id, target.game);
        return true;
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
        return targets.containsKey(player.getUniqueId());
    }

    private void bind(Player player, Target target) {
        UUID id = player.getUniqueId();
        target.connection = player;
        if (!valid(id, target)) {
            target.invalid = true;
        } else if (target.status == GameStatus.WAITING && target.seat == null) {
            target.seat = seats.reserve(id, target.game, id, target.game.countPlayers(), target.game.getMaxPlayers());
            if (target.seat == null) target.invalid = true;
        }
        remember(id, target, 1200L);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onLogin(PlayerLoginEvent event) {
        if (event.getResult() != PlayerLoginEvent.Result.ALLOWED) return;
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        Target target = targets.get(id);
        if (target == null) return;
        if (Bukkit.getPlayer(id) != null || target.connection != null) {
            event.disallow(PlayerLoginEvent.Result.KICK_OTHER, "§c旧连接尚未退出，请重新加入。");
            return;
        }
        bind(player, target);
        if (target.invalid && !player.hasPermission("aerreport.staff.main")) {
            event.disallow(PlayerLoginEvent.Result.KICK_FULL, FULL);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onLoginResult(PlayerLoginEvent event) {
        if (event.getResult() != PlayerLoginEvent.Result.ALLOWED) clearConnection(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSpawn(PlayerSpawnLocationEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        Target target = targets.get(id);
        if (target == null) {
            Location location = plugin.getRoomSelection().lobbySpawn(player);
            if (location != null) event.setSpawnLocation(location.clone());
        } else if ((target.connection == null || target.connection == player) && valid(id, target)) {
            Location spawn = RedisMatch.spawn(target.game);
            if (spawn != null) event.setSpawnLocation(spawn.clone());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Target target = targets.get(player.getUniqueId());
        if (target == null && !RoomTeleportListener.isPatrolling(player)) return;
        event.setJoinMessage(null);
        // AerReport restores the patrol marker at HIGHEST too. Wait for its handler regardless of registration order.
        if (player.hasPermission("aerreport.staff.main")) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline() && Bukkit.getPlayer(player.getUniqueId()) == player) finishJoin(player);
            }, 1L);
        } else {
            finishJoin(player);
        }
    }

    private void enterPatrol(Player player, Target target) {
        // Only a forwarded report can initiate spectator admission. AerReport supplies the exact TP afterwards.
        if (target.source == Source.REPORT && target.status == GameStatus.RUNNING && enter(player, target)) {
            RoomTeleportListener.restorePatrol(player);
        }
    }

    private void finishJoin(Player player) {
        UUID id = player.getUniqueId();
        Target target = targets.get(id);
        if (target != null && target.connection != null && target.connection != player) {
            player.kickPlayer(FULL);
            return;
        }
        if (RoomTeleportListener.isPatrolling(player)) {
            if (target != null) {
                try {
                    enterPatrol(player, target);
                } finally {
                    discard(id, target);
                }
            }
            return;
        }
        if (target == null) return;
        try {
            if (!enter(player, target)) player.kickPlayer(FULL);
        } finally {
            discard(id, target);
        }
    }

    void left(Player player, org.screamingsandals.bedwars.api.game.Game game) {
        participants.remove(player.getUniqueId(), game);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        clearConnection(player);
        participants.remove(player.getUniqueId());
    }

    private void clearConnection(Player player) {
        UUID id = player.getUniqueId();
        Target target = targets.get(id);
        if (target != null && target.connection == player) discard(id, target);
    }

    private void remember(UUID id, Target target, long ticks) {
        if (target.timeout != null) target.timeout.cancel();
        targets.put(id, target);
        target.timeout = Bukkit.getScheduler().runTaskLater(plugin, () -> discard(id, target), ticks);
    }

    private void discard(UUID id, Target target) {
        if (!targets.remove(id, target)) return;
        target.timeout.cancel();
        seats.release(id, target.seat);
    }

    // Rebuilding may reuse the very same Game object. Never carry a ticket into the next round.
    void invalidate(org.screamingsandals.bedwars.api.game.Game game) {
        targets.forEach((id, target) -> {
            if (target.game == game) {
                target.invalid = true;
                seats.release(id, target.seat);
            }
        });
        participants.values().removeIf(current -> current == game);
    }

    void clear() {
        new HashMap<>(targets).forEach(this::discard);
        participants.clear();
    }
}
