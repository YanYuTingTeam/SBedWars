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

import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.ComponentBuilder;
import net.md_5.bungee.api.chat.HoverEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.entity.Player;
import org.screamingsandals.bedwars.Main;
import org.screamingsandals.bedwars.api.game.GameStatus;
import org.screamingsandals.bedwars.game.Game;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

final class RoomMenu {
    private RoomMenu() {
    }

    static boolean shouldShow(Player player) {
        return player.hasPermission("bw.bypass") && Main.getGameNames().size() > 1;
    }

    private static int priority(Game game) {
        if (game.getStatus() == GameStatus.RUNNING) return 0;
        return game.getStatus() == GameStatus.WAITING ? 1 : 2;
    }

    static void show(Player player, Predicate<Game> canJoin) {
        List<Game> games = new ArrayList<>();
        for (String name : Main.getGameNames()) games.add(Main.getGame(name));
        if (games.isEmpty()) {
            player.sendMessage("§c没有可加入的游戏！");
            return;
        }
        games.sort(Comparator.comparingInt(RoomMenu::priority)
                .thenComparing(Comparator.comparingInt(Game::countPlayers).reversed())
                .thenComparing(Game::getName));
        player.sendMessage("§6§l请选择你要加入的游戏：");
        TextComponent line = new TextComponent("");
        line.addExtra(button("§c[快速加入] ", "§7优先加入人数最多的可用等待房间",
                Main.isGameExists("random") ? "/bw join" : "/bw join random"));
        for (Game game : games) {
            boolean available = canJoin.test(game);
            String color = !available ? "§8" : game.getStatus() == GameStatus.RUNNING ? "§a" : "§b";
            String action = !available ? "§c暂不可加入" : game.getStatus() == GameStatus.RUNNING ? "§a点击旁观" : "§b点击加入";
            String hover = action + " §f" + game.getName() + "\n§7玩家：§f" + game.countPlayers() + "/" + game.getMaxPlayers()
                    + "\n§7状态：§f" + game.getStatus().name();
            line.addExtra(button(color + "[" + game.getName() + "] ", hover, available ? "/bw join " + game.getName() : null));
        }
        player.spigot().sendMessage(line);
    }

    private static TextComponent button(String label, String hover, String command) {
        TextComponent component = new TextComponent(label);
        component.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder(hover).create()));
        if (command != null) component.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
        return component;
    }
}
