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
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.metadata.MetadataValue;
import org.bukkit.scheduler.BukkitTask;
import org.screamingsandals.bedwars.Main;
import org.screamingsandals.bedwars.api.events.BedwarsPlayerLeaveEvent;
import org.screamingsandals.bedwars.api.game.GameStatus;
import org.screamingsandals.bedwars.game.Game;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/** Keep command teleports and AerReport patrols in the room containing their destination. */
final class RoomTeleportListener implements Listener {
    private final Main plugin;
    private final RedisPlayerListener players;
    private final Set<Player> transferring = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Player, BukkitTask> restores = new IdentityHashMap<>();

    RoomTeleportListener(Main plugin, RedisPlayerListener players) {
        this.plugin = plugin;
        this.players = players;
    }

    static boolean isPatrolling(Player player) {
        for (MetadataValue value : player.getMetadata("aerreport:patrol")) {
            if (value.asBoolean()) return true;
        }
        return false;
    }

    static void restorePatrol(Player player) {
        if (!isPatrolling(player)) return;
        player.setGameMode(GameMode.SPECTATOR);
        player.setAllowFlight(true);
        player.setFlying(true);
    }

    private Game destination(Player player, Location to) {
        for (String name : Main.getGameNames()) {
            Game game = Main.getGame(name);
            if (game.getWorld() == to.getWorld() && game.getPos1() != null && game.getPos2() != null
                    && game.isLocationInArena(to)) return game;
        }
        // A waiting lobby can be outside its arena, or shared by several arenas.
        Game nearest = null;
        double distance = 1.0;
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (other == player || other.getWorld() != to.getWorld()) continue;
            double squared = other.getLocation().distanceSquared(to);
            if (squared >= distance) continue;
            Game game = (Game) plugin.getGameOfPlayer(other);
            if (game != null) {
                nearest = game;
                distance = squared;
            }
        }
        return nearest;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (transferring.contains(player) || players.hasTarget(player)) return;
        boolean patrol = isPatrolling(player);
        if (!patrol && event.getCause() != PlayerTeleportEvent.TeleportCause.COMMAND) return;
        Location to = event.getTo();
        if (to == null || to.getWorld() == null) return;
        Game current = (Game) plugin.getGameOfPlayer(player);
        // Paper may finish the room's own spawn teleport later, even in a shared lobby.
        if (current != null && event.getCause() == PlayerTeleportEvent.TeleportCause.PLUGIN
                && (to.equals(current.getLobbySpawn()) || to.equals(current.getSpectatorSpawn()))) return;
        cancelRestore(player);
        Game game = destination(player, to);
        if (game == null || game == current) return;
        event.setCancelled(true);
        if (!players.canJoin(game)) {
            player.sendMessage("§c目标游戏当前无法加入。");
            return;
        }
        Location target = to.clone();
        World world = to.getWorld();
        GameStatus status = game.getStatus();
        transferring.add(player);
        try {
            if (!players.join(player, game)) return;
        } finally {
            transferring.remove(player);
        }
        restores.put(player, Bukkit.getScheduler().runTaskLater(plugin, () -> {
            restores.remove(player);
            if (!player.isOnline() || players.isStopping() || plugin.getGameOfPlayer(player) != game
                    || game.getStatus() != status || RedisMatch.spawn(game) == null
                    || Bukkit.getWorld(world.getUID()) != world || (patrol && !isPatrolling(player))) return;
            transferring.add(player);
            try {
                if (player.teleport(target) && patrol) restorePatrol(player);
            } finally {
                transferring.remove(player);
            }
        }, 20L));
    }

    private void cancelRestore(Player player) {
        BukkitTask task = restores.remove(player);
        if (task != null) task.cancel();
    }

    @EventHandler
    public void onLeave(BedwarsPlayerLeaveEvent event) {
        cancelRestore(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancelRestore(event.getPlayer());
    }

    void clear() {
        restores.values().forEach(BukkitTask::cancel);
        restores.clear();
        transferring.clear();
    }
}
