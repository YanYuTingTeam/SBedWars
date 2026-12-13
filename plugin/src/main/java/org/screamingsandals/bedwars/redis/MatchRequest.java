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

import java.util.UUID;

/** Wire format shared with BedwarsRel and AerJoiner. */
final class MatchRequest {
    static final String MATCH = "bedwars:match";
    static final String PREPARE = MATCH + ":prepare";
    static final String READY = "ready";
    static final String JOINED = "joined";
    static final String RESERVED = "reserved";
    static final String SEATED = "seated";
    static final String FULL = "full";
    static final String UNAVAILABLE = "unavailable";

    final UUID playerId;
    final String mode;
    final String arena;
    final UUID requestId;
    final UUID ticket; // Only AerJoiner main supplies a ticket. Five-field retries use the player UUID.

    String accepted(boolean local) {
        if (ticket != null) return local ? SEATED : RESERVED;
        return local ? JOINED : READY;
    }

    private MatchRequest(UUID playerId, String mode, String arena, UUID requestId, UUID ticket) {
        this.playerId = playerId;
        this.mode = mode;
        this.arena = arena;
        this.requestId = requestId;
        this.ticket = ticket;
    }

    static MatchRequest parse(String channel, String message, String address) {
        boolean prepare = PREPARE.equals(channel);
        if (!prepare && !MATCH.equals(channel)) return null;
        String[] fields = message.split(",", 8);
        if (prepare ? fields.length != 5 && fields.length != 7 : fields.length != 4) return null;
        if (!address.equals(fields[3].trim())) return null;
        String mode = fields[1].trim();
        String arena = fields[2].trim();
        if (!validName(mode) || (arena.isEmpty() ? prepare : !validName(arena))) return null;
        try {
            UUID player = uuid(fields[0]);
            UUID id = prepare ? uuid(fields[4]) : null;
            UUID ticket = fields.length == 7 ? uuid(fields[5]) : null;
            // AerJoiner reserves only the sender. AerParty followers arrive independently.
            if (ticket != null && !player.equals(uuid(fields[6]))) return null;
            return new MatchRequest(player, mode, arena, id, ticket);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static UUID uuid(String field) {
        String text = field.trim();
        UUID parsed = UUID.fromString(text);
        if (!parsed.toString().equalsIgnoreCase(text)) throw new IllegalArgumentException("Invalid UUID");
        return parsed;
    }

    static boolean validName(String name) {
        return !name.trim().isEmpty() && name.equals(name.trim()) && !name.contains(":") && !name.contains(",");
    }

    static String autoMode(int maxPlayers, int teamSize) {
        if (maxPlayers == 8 && teamSize == 1) return "solo";
        if (maxPlayers == 16 && teamSize == 2) return "dul";
        if (maxPlayers == 16 && teamSize == 4) return "44";
        if (maxPlayers == 32) return "32";
        if (maxPlayers == 64) return "64";
        return "";
    }
}
