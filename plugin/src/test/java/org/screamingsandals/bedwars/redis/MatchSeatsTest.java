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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.*;

public class MatchSeatsTest {
    private final AtomicLong clock = new AtomicLong();
    private final MatchSeats<Object> seats = new MatchSeats<>(clock::get);
    private final Object room = new Object();
    private final UUID leader = UUID.randomUUID();
    private final UUID member = UUID.randomUUID();

    @Test
    public void admitsFollowersOnlyWhileSpaceRemains() {
        assertNotNull(seats.reserve(leader, room, leader, 14, 16));
        assertNotNull(seats.reserve(member, room, member, 14, 16));
        assertNull(seats.reserve(UUID.randomUUID(), room, UUID.randomUUID(), 14, 16));
        assertFalse(seats.protects(room, leader, 14, 16));
        assertTrue(seats.protects(room, null, 14, 16));
        assertFalse(seats.protects(new Object(), null, 14, 16));
        seats.release(leader, seats.active(leader));
        assertFalse(seats.protects(room, member, 15, 16));
        assertTrue(seats.protects(room, leader, 15, 16));
        assertNull(seats.reserve(leader, room, leader, 16, 16));
    }

    @Test
    public void retransmissionsAreIdempotentAndOldCleanupCannotRemoveANewTicket() {
        UUID ticket = UUID.randomUUID();
        MatchSeats.Seat<Object> initial = seats.reserve(leader, room, ticket, 15, 16);
        assertNotNull(initial);
        assertNull(seats.reserve(leader, room, member, 15, 16));
        assertNull(seats.reserve(leader, new Object(), ticket, 0, 16));
        MatchSeats.Seat<Object> retry = seats.reserve(leader, room, ticket, 15, 16);
        assertNotNull(retry);
        seats.release(leader, initial);
        assertSame(retry, seats.active(leader));
        assertNull(seats.reserve(member, room, member, 15, 16));
        seats.release(leader, retry);
        assertNotNull(seats.reserve(member, room, member, 15, 16));
    }

    @Test
    public void expiryDoesNotDependOnBukkitTickRate() {
        assertNotNull(seats.reserve(leader, room, leader, 15, 16));
        clock.set(TimeUnit.SECONDS.toNanos(30) - 1);
        assertTrue(seats.protects(room, member, 15, 16));
        clock.incrementAndGet();
        assertNull(seats.active(leader));
        assertFalse(seats.protects(room, member, 15, 16));
        assertNotNull(seats.reserve(member, room, member, 15, 16));
    }
}
