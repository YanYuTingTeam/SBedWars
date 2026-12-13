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

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.UUID;

/** ServerShout sends two UTF strings through a player already on the target server. */
final class ServerInvite {
    final UUID playerId;
    final UUID inviterId;

    private ServerInvite(UUID playerId, UUID inviterId) {
        this.playerId = playerId;
        this.inviterId = inviterId;
    }

    static ServerInvite parse(String channel, byte[] message) {
        if (!("BungeeCord".equals(channel) || "bungeecord:main".equals(channel)) || message == null) return null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            if (!"serverinvite".equals(in.readUTF())) return null;
            String[] fields = in.readUTF().split(",", -1);
            if (in.available() != 0 || fields.length != 2) return null;
            String player = fields[0].trim();
            String inviter = fields[1].trim();
            UUID playerId = UUID.fromString(player);
            UUID inviterId = UUID.fromString(inviter);
            if (!playerId.toString().equalsIgnoreCase(player) || !inviterId.toString().equalsIgnoreCase(inviter)) return null;
            return new ServerInvite(playerId, inviterId);
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }
}
