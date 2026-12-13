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

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;
import org.screamingsandals.bedwars.Main;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/** Compatibility entry point for the former addon. Reloading this file never restarts a game or Redis. */
final class RoomCommand implements TabExecutor {
    private final RoomSelection rooms;
    private final RoomSettings settings;

    RoomCommand(RoomSelection rooms, RoomSettings settings) {
        this.rooms = rooms;
        this.settings = settings;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!settings.allowed(sender)) {
            sender.sendMessage(settings.message("no-permission"));
            return true;
        }
        String action = args.length == 0 ? "list" : args[0].toLowerCase(Locale.ROOT);
        if (action.equals("reload")) {
            sender.sendMessage(settings.message(settings.reload() ? "reloaded" : "reload-failed"));
            return true;
        }
        if (!(sender instanceof Player) || !settings.enabled()) {
            sender.sendMessage(settings.message("unavailable"));
            return true;
        }
        Player player = (Player) sender;
        switch (action) {
            case "list": return rooms.show(player);
            case "quick": return rooms.select(player, "");
            case "join": return args.length > 1 && rooms.select(player, String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
            case "lobby": rooms.returnToLobby(player); return true;
            default: return false;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!settings.allowed(sender) || args.length == 0) return Collections.emptyList();
        List<String> options;
        if (args.length == 1) options = Arrays.asList("quick", "join", "lobby", "list", "reload");
        else if (args.length == 2 && args[0].equalsIgnoreCase("join")) options = Main.getGameNames();
        else return Collections.emptyList();
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return options.stream().filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix)).collect(Collectors.toList());
    }
}
