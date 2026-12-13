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
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.PluginManager;
import org.screamingsandals.bedwars.game.Game;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.RedisClient;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.time.Duration;
import java.util.Collections;

final class RedisSettings {
    final String address;
    private final String mode;
    private final String prefix;

    RedisSettings(ConfigurationSection config) {
        String configured = config.getString("server-address", "").trim();
        address = configured.isEmpty() ? serverIp() + ":" + Bukkit.getPort() : configured;
        String[] parts = address.split(":", -1);
        if (parts.length != 2 || !MatchRequest.validName(parts[0]) || !parts[1].matches("[0-9]{1,5}")
                || Integer.parseInt(parts[1]) < 1 || Integer.parseInt(parts[1]) > 65535) {
            throw new IllegalArgumentException("redis.server-address must use host:port");
        }
        mode = config.getString("mode", "").trim();
        if (!mode.isEmpty() && !MatchRequest.validName(mode)) {
            throw new IllegalArgumentException("Invalid redis.mode");
        }
        PluginManager plugins = Bukkit.getPluginManager();
        prefix = (plugins.getPlugin("SBedwarsXP") == null && plugins.getPlugin("BedwarsXP") == null ? "" : "xp")
                + (plugins.getPlugin("CrackShot") == null ? "" : "gun")
                + (plugins.getPlugin("BedwarsKit") == null ? "" : "kit");
    }

    String modeFor(Game game) {
        if (!mode.isEmpty()) return mode;
        if (game.getTeams().isEmpty()) return "";
        String type = MatchRequest.autoMode(game.getMaxPlayers(), game.getTeams().get(0).getMaxPlayers());
        return type.isEmpty() ? "" : prefix + type;
    }

    private static String serverIp() {
        String host = Bukkit.getIp();
        if (host != null && !host.isEmpty() && !host.equals("0.0.0.0") && !host.contains(":")) return host;
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isUp() || network.isLoopback()) continue;
                for (InetAddress ip : Collections.list(network.getInetAddresses())) {
                    if (ip instanceof Inet4Address && !ip.isLoopbackAddress()) return ip.getHostAddress();
                }
            }
        } catch (SocketException e) {
            throw new IllegalStateException("Cannot detect local IPv4, configure redis.server-address", e);
        }
        return "127.0.0.1";
    }

    static RedisClient createClient(ConfigurationSection config) {
        ConnectionPoolConfig pool = new ConnectionPoolConfig();
        // Pub/Sub occupies one connection for the lifetime of the subscription.
        pool.setMaxTotal(Math.max(2, config.getInt("max-connections", 20)));
        pool.setMaxIdle(Math.min(pool.getMaxTotal(), config.getInt("pool-config.max-idle", 10)));
        pool.setMinIdle(config.getInt("pool-config.min-idle", 2));
        pool.setMaxWait(Duration.ofSeconds(2));
        pool.setTestOnBorrow(true);
        pool.setTestWhileIdle(true);
        DefaultJedisClientConfig.Builder client = DefaultJedisClientConfig.builder()
                .connectionTimeoutMillis(2000).socketTimeoutMillis(2000).ssl(config.getBoolean("ssl"));
        String username = config.getString("username", "");
        String password = config.getString("password", "");
        if (!username.isEmpty()) client.user(username);
        if (!password.isEmpty()) client.password(password);
        return RedisClient.builder().hostAndPort(config.getString("host", "127.0.0.1"), config.getInt("port", 6379))
                .clientConfig(client.build()).poolConfig(pool).build();
    }
}
