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
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

final class RoomMenu {
    private RoomMenu() {
    }

    enum State {
        RUNNING("running"), WAITING("waiting"), IDLE("idle"), STOPPED("stopped");
        final String key;
        State(String key) { this.key = key; }

        static State of(GameStatus status, int players, int minimum) {
            if (status == GameStatus.RUNNING) return RUNNING;
            if (status != GameStatus.WAITING) return STOPPED;
            return players >= Math.max(1, minimum) ? WAITING : IDLE;
        }
    }

    static void show(Player player, RoomSettings settings, Predicate<Game> canJoin) {
        Map<State, List<Game>> rows = new EnumMap<>(State.class);
        for (State state : State.values()) rows.put(state, new ArrayList<>());
        for (String name : Main.getGameNames()) {
            Game game = Main.getGame(name);
            rows.get(State.of(game.getStatus(), game.countPlayers(), game.getMinPlayers())).add(game);
        }
        TextComponent header = new TextComponent(settings.text("menu.header") + " ");
        header.addExtra(button(settings.text("menu.quick-join"), settings.lines("menu.quick-join-hover"), "/sbwjoin quick"));
        player.spigot().sendMessage(header);
        rows.forEach((state, games) -> {
            if (games.isEmpty() && settings.config().getBoolean("menu.hide-empty-rows")) return;
            games.sort(Comparator.comparingInt(Game::countPlayers).reversed().thenComparing(Game::getName));
            TextComponent row = new TextComponent(settings.text("menu.labels." + state.key));
            if (games.isEmpty()) row.addExtra("§7无");
            for (Game game : games) {
                boolean available = canJoin.test(game);
                String name = game.getName();
                String color = settings.text("menu.colors." + (available ? state.key : "stopped"));
                String hover = settings.lines("menu.hover." + (!available ? "stopped" : state == State.RUNNING ? "running" : "normal"))
                        .replace("{game}", name).replace("{status}", game.getStatus().name())
                        .replace("{players}", String.valueOf(game.countPlayers()))
                        .replace("{maxplayers}", String.valueOf(game.getMaxPlayers()));
                row.addExtra(button(color + "[" + name + "] ", hover, available ? "/sbwjoin join " + name : null));
            }
            player.spigot().sendMessage(row);
        });
    }

    private static TextComponent button(String label, String hover, String command) {
        TextComponent component = new TextComponent(label);
        component.setHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, new ComponentBuilder(hover).create()));
        if (command != null) component.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command));
        return component;
    }
}
