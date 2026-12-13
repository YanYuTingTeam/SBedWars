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
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.screamingsandals.bedwars.Main;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.logging.Level;

/** Settings owned by BedWars. The old addon directory is consulted only for the initial import. */
final class RoomSettings {
    static final String FILE = "server-joiner.yml";
    private static final String OLD_PERMISSION = "sbedwarsserverjoiner.admin";
    private final Main plugin;
    private final YamlConfiguration defaults = new YamlConfiguration();
    private YamlConfiguration config;

    RoomSettings(Main plugin) {
        this.plugin = plugin;
        try (InputStream stream = plugin.getResource(FILE)) {
            if (stream == null) throw new IOException("Missing " + FILE);
            defaults.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        } catch (IOException | InvalidConfigurationException ex) {
            throw new IllegalStateException("Invalid bundled " + FILE, ex);
        }
        config = defaults;
        reload();
    }

    boolean reload() {
        File file = new File(plugin.getDataFolder(), FILE);
        File legacy = new File(plugin.getDataFolder().getParentFile(), "SBedwarsServerJoiner/config.yml");
        YamlConfiguration next = new YamlConfiguration();
        try {
            if (!file.exists() && legacy.isFile()) {
                next.load(legacy);
                next.set("enabled-without-redis", true);
                next.setDefaults(defaults);
                next.options().copyDefaults(true);
                next.save(file);
                plugin.getLogger().info("Imported " + legacy + " into " + file);
            } else {
                if (!file.exists()) plugin.saveResource(FILE, false);
                next.load(file);
            }
            next.setDefaults(defaults);
            config = next;
            return true;
        } catch (IOException | InvalidConfigurationException | IllegalArgumentException ex) {
            plugin.getLogger().log(Level.WARNING, "Cannot load " + file + "; retaining previous room settings", ex);
            return false;
        }
    }

    boolean enabled() {
        return plugin.getRedisMatch() != null || config.getBoolean("enabled-without-redis");
    }

    boolean admin(CommandSender sender) {
        return sender.isOp() || sender.hasPermission(OLD_PERMISSION)
                || sender.hasPermission(config.getString("admin-permission", OLD_PERMISSION));
    }

    boolean allowed(CommandSender sender) {
        return sender.hasPermission("bw.bypass") || admin(sender);
    }

    Location lobby() {
        String name = config.getString("lobby.world", "").trim();
        World world = name.isEmpty() ? (Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().get(0)) : Bukkit.getWorld(name);
        if (world == null) return null;
        if (!config.getBoolean("lobby.use-custom-location")) return world.getSpawnLocation();
        return new Location(world, config.getDouble("lobby.x"), config.getDouble("lobby.y"), config.getDouble("lobby.z"),
                (float) config.getDouble("lobby.yaw"), (float) config.getDouble("lobby.pitch"));
    }

    YamlConfiguration config() {
        return config;
    }

    String text(String path) {
        return ChatColor.translateAlternateColorCodes('&', config.getString(path, defaults.getString(path, "")));
    }

    String lines(String path) {
        return ChatColor.translateAlternateColorCodes('&', String.join("\n", config.getStringList(path)));
    }

    String message(String key) {
        return text("messages.prefix") + text("messages." + key).replace("{world}", config.getString("lobby.world", ""));
    }
}
