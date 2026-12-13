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

/** ServerShout and AerParty send two UTFs directly. AerReport uses BungeeCord Forward. */
final class ServerInvite {
    final UUID playerId;
    final UUID inviterId;
    final boolean forwarded;

    private ServerInvite(UUID playerId, UUID inviterId, boolean forwarded) {
        this.playerId = playerId;
        this.inviterId = inviterId;
        this.forwarded = forwarded;
    }

    /** AerJoiner MOTD compatibility only. This notification carries no arena or ticket. */
    static UUID legacyMatch(String channel, byte[] message) {
        if (!("BungeeCord".equals(channel) || "bungeecord:main".equals(channel)) || message == null) return null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            if (!"SBWJoinerMatch".equals(in.readUTF()) || in.readUnsignedShort() != in.available()) return null;
            String raw = in.readUTF();
            UUID id = UUID.fromString(raw);
            return in.available() == 0 && id.toString().equalsIgnoreCase(raw) ? id : null;
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }

    static ServerInvite parse(String channel, byte[] message) {
        if (!("BungeeCord".equals(channel) || "bungeecord:main".equals(channel)) || message == null) return null;
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(message))) {
            String sub = in.readUTF();
            boolean forwarded = "BungeeCord".equals(sub) || "bungeecord:main".equals(sub);
            if (forwarded) {
                int length = in.readUnsignedShort();
                if (length != in.available()) return null;
                sub = in.readUTF();
            }
            if (!"serverinvite".equals(sub)) return null;
            String[] fields = in.readUTF().split(",", -1);
            if (in.available() != 0 || fields.length != 2) return null;
            String player = fields[0].trim();
            String inviter = fields[1].trim();
            UUID playerId = UUID.fromString(player);
            UUID inviterId = UUID.fromString(inviter);
            if (!playerId.toString().equalsIgnoreCase(player) || !inviterId.toString().equalsIgnoreCase(inviter)) return null;
            return new ServerInvite(playerId, inviterId, forwarded);
        } catch (IOException | IllegalArgumentException ignored) {
            return null;
        }
    }
}
