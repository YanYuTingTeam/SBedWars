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

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Backend-local, main-thread reservations. Only players already in the game count towards the published population. */
final class MatchSeats<G> {
    private static final long HOLD = TimeUnit.SECONDS.toNanos(30);
    private final Map<UUID, Seat<G>> held = new HashMap<>();
    private final LongSupplier clock;

    MatchSeats(LongSupplier clock) {
        this.clock = clock;
    }

    static final class Seat<G> {
        final G game;
        final UUID ticket;
        final long deadline;

        Seat(G game, UUID ticket, long deadline) {
            this.game = game;
            this.ticket = ticket;
            this.deadline = deadline;
        }
    }

    Seat<G> active(UUID player) {
        Seat<G> seat = held.get(player);
        return seat != null && clock.getAsLong() - seat.deadline < 0 ? seat : null;
    }

    boolean protects(G game, UUID entrant, int playing, int capacity) {
        long now = clock.getAsLong();
        int others = 0;
        for (Map.Entry<UUID, Seat<G>> entry : held.entrySet()) {
            Seat<G> seat = entry.getValue();
            if (seat.game == game && now - seat.deadline < 0 && !entry.getKey().equals(entrant)) others++;
        }
        return others > 0 && (long) playing + others >= capacity;
    }

    Seat<G> reserve(UUID player, G game, UUID ticket, int playing, int capacity) {
        Seat<G> current = active(player);
        if (current != null && (current.game != game || !current.ticket.equals(ticket))) return null;
        if (playing >= capacity || protects(game, player, playing, capacity)) return null;
        // Give retries a new identity so a late timeout/cancellation cannot release a newer request.
        Seat<G> seat = new Seat<>(game, ticket, clock.getAsLong() + HOLD);
        held.put(player, seat);
        return seat;
    }

    void release(UUID player, Seat<G> seat) {
        if (seat != null) held.remove(player, seat);
    }
}
