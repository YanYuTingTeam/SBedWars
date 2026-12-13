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
import org.screamingsandals.bedwars.api.game.GameStatus;
import org.screamingsandals.bedwars.redis.RoomMenu.State;

import static org.junit.Assert.assertEquals;

public class RoomMenuTest {
    @Test
    public void separatesWaitingRoomsAtTheCountdownThreshold() {
        assertEquals(State.IDLE, State.of(GameStatus.WAITING, 0, 0));
        assertEquals(State.IDLE, State.of(GameStatus.WAITING, 3, 4));
        assertEquals(State.WAITING, State.of(GameStatus.WAITING, 4, 4));
        assertEquals(State.WAITING, State.of(GameStatus.WAITING, 7, 4));
    }

    @Test
    public void onlyRunningGamesAreShownAsSpectatorDestinations() {
        assertEquals(State.RUNNING, State.of(GameStatus.RUNNING, 3, 4));
        assertEquals(State.STOPPED, State.of(GameStatus.GAME_END_CELEBRATING, 3, 4));
        assertEquals(State.STOPPED, State.of(GameStatus.REBUILDING, 0, 4));
        assertEquals(State.STOPPED, State.of(GameStatus.DISABLED, 0, 4));
    }
}
