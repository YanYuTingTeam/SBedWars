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
import org.bukkit.scheduler.BukkitTask;
import org.screamingsandals.bedwars.Main;
import org.screamingsandals.bedwars.api.game.GameStatus;
import org.screamingsandals.bedwars.game.Game;
import org.spigotmc.event.player.PlayerSpawnLocationEvent;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;

/** Accessed only from Bukkit's main thread. A preparation selects a room, it does not reserve a seat. */
final class RedisPlayerListener implements Listener {
    private static final String FAILED = "§c目标游戏已不可用，请从大厅重新加入。";
    private final Main plugin;
    private final RedisSettings settings;
    private boolean stopping;
    private final Map<UUID, Target> pending = new HashMap<>();
    // Bind a consumed preparation to this specific login, not a later session of the same UUID.
    private final Map<Player, Target> loggingIn = new IdentityHashMap<>();

    private static final class Target {
        final Game game;
        final MatchRequest request;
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

    private Game bestRoom(String mode) {
        Game best = null;
        for (String name : Main.getGameNames()) {
            Game game = Main.getGame(name);
            if (game.getStatus() == GameStatus.WAITING && mode.equals(settings.modeFor(game)) && canJoin(game)
                    && (best == null || game.countPlayers() > best.countPlayers())) {
                best = game;
            }
        }
        return best;
    }

    private boolean canJoin(Game game) {
        if (RedisMatch.spawn(game) == null) return false;
        if (game.getStatus() == GameStatus.RUNNING) return game.getOriginalOrInheritedSpectatorJoin();
        return game.countPlayers() < game.getMaxPlayers();
    }

    private boolean valid(Target target) {
        return !stopping && !target.invalid && target.game.getStatus() == target.status
                && target.request.mode.equals(settings.modeFor(target.game)) && canJoin(target.game);
    }

    private boolean join(Player player, Game game) {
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
        if (target == null || !valid(target)) return;
        Location spawn = RedisMatch.spawn(target.game);
        event.setSpawnLocation(spawn.clone());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Target target = remove(loggingIn, player);
        Target late = remove(pending, player.getUniqueId());
        if (target == null) target = late;
        if (target == null) return;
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
