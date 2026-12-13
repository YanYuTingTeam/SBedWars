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

import org.junit.Test;

import java.util.UUID;

import static org.junit.Assert.*;

public class MatchRequestTest {
    private final String address = "127.0.0.1:25565";
    private final UUID player = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final String legacy = player + ",dul,Airshow," + address;

    @Test
    public void matchesBedwarsRelModes() {
        assertEquals("solo", MatchRequest.autoMode(8, 1));
        assertEquals("dul", MatchRequest.autoMode(16, 2));
        assertEquals("44", MatchRequest.autoMode(16, 4));
        assertEquals("32", MatchRequest.autoMode(32, 8));
        assertEquals("64", MatchRequest.autoMode(64, 16));
        assertEquals("", MatchRequest.autoMode(16, 1));
    }

    @Test
    public void matchesBothWireFormats() {
        MatchRequest prepared = MatchRequest.parse(MatchRequest.PREPARE, legacy + "," + id, address);
        assertEquals(id, prepared.requestId);
        assertEquals("ready", prepared.accepted(false));
        assertEquals("joined", prepared.accepted(true));
        assertEquals(player, prepared.playerId);
        assertEquals("dul", prepared.mode);
        assertEquals("Airshow", prepared.arena);
        assertNull(MatchRequest.parse(MatchRequest.MATCH, legacy, address).requestId);
        assertEquals("", MatchRequest.parse(MatchRequest.MATCH, player + ",44,," + address, address).arena);
    }

    @Test
    public void acceptsOnlyTheSenderForTicketedTransfers() {
        UUID ticket = UUID.randomUUID();
        String prefix = legacy + "," + id + "," + ticket + ",";
        MatchRequest prepared = MatchRequest.parse(MatchRequest.PREPARE, prefix + player, address);
        assertEquals(id, prepared.requestId);
        assertEquals(ticket, prepared.ticket);
        assertEquals("reserved", prepared.accepted(false));
        assertEquals("seated", prepared.accepted(true));
        assertNull(MatchRequest.parse(MatchRequest.PREPARE, prefix + UUID.randomUUID(), address));
        assertNull(MatchRequest.parse(MatchRequest.PREPARE, prefix + player + ";" + id, address));
        assertNull(MatchRequest.parse(MatchRequest.PREPARE, prefix + player + ",extra", address));
        assertNull(MatchRequest.parse(MatchRequest.PREPARE, legacy + "," + id + ",1-2-3-4-5," + player, address));
        assertNull(MatchRequest.parse(MatchRequest.MATCH, prefix + player, address));
    }

    @Test
    public void ignoresOtherAddressesAndInvalidRequests() {
        assertNull(MatchRequest.parse(MatchRequest.PREPARE, legacy + "," + id, "127.0.0.1:25566"));
        assertNull(MatchRequest.parse(MatchRequest.PREPARE, legacy, address));
        assertNull(MatchRequest.parse(MatchRequest.PREPARE, legacy + ",bad-id", address));
        assertNull(MatchRequest.parse(MatchRequest.PREPARE, legacy + "," + id + ",extra", address));
        assertNull(MatchRequest.parse(MatchRequest.PREPARE, player + ",44,," + address + "," + id, address));
        assertNull(MatchRequest.parse(MatchRequest.MATCH, "bad-uuid,44,test," + address, address));
        assertFalse(MatchRequest.validName("a:b"));
        assertFalse(MatchRequest.validName("a,b"));
    }
}
