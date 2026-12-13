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

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.Assert.*;

public class ServerInviteTest {
    private final UUID player = UUID.randomUUID();
    private final UUID inviter = UUID.randomUUID();

    private byte[] encode(String subChannel, String data) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF(subChannel);
            out.writeUTF(data);
        }
        return bytes.toByteArray();
    }

    @Test
    public void decodesServerShoutPlayerBeforeInviter() throws IOException {
        byte[] data = encode("serverinvite", player + "," + inviter);
        for (String channel : Arrays.asList("BungeeCord", "bungeecord:main")) {
            ServerInvite invite = ServerInvite.parse(channel, data);
            assertFalse(invite.forwarded);
            assertEquals(player, invite.playerId);
            assertEquals(inviter, invite.inviterId);
        }
    }

    @Test
    public void legacyMatchNotificationIsNotAnArenaInvite() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF("SBWJoinerMatch");
            out.writeShort(38);
            out.writeUTF(player.toString());
        }
        byte[] packet = bytes.toByteArray();
        assertEquals(player, ServerInvite.legacyMatch("BungeeCord", packet));
        assertNull(ServerInvite.parse("BungeeCord", packet));
        assertNull(ServerInvite.legacyMatch("other", packet));
        assertNull(ServerInvite.legacyMatch("BungeeCord", Arrays.copyOf(packet, packet.length - 1)));
        assertNull(ServerInvite.legacyMatch("BungeeCord", Arrays.copyOf(packet, packet.length + 1)));
        assertNull(ServerInvite.legacyMatch("BungeeCord", encode("serverinvite", player + "," + inviter)));
    }

    @Test
    public void decodesAerReportForwardAndChecksPayloadLength() throws IOException {
        byte[] inner = encode("serverinvite", player + "," + inviter);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF("BungeeCord");
            out.writeShort(inner.length);
            out.write(inner);
        }
        byte[] envelope = bytes.toByteArray();
        ServerInvite invite = ServerInvite.parse("BungeeCord", envelope);
        assertTrue(invite.forwarded);
        assertEquals(player, invite.playerId);
        assertEquals(inviter, invite.inviterId);
        assertNull(ServerInvite.parse("BungeeCord", Arrays.copyOf(envelope, envelope.length - 1)));
        assertNull(ServerInvite.parse("BungeeCord", Arrays.copyOf(envelope, envelope.length + 1)));
        envelope[envelope.length - inner.length - 1]--;
        assertNull(ServerInvite.parse("BungeeCord", envelope));
    }

    @Test
    public void ignoresUnrelatedAndIncompleteMessages() throws IOException {
        String data = player + "," + inviter;
        byte[] message = encode("serverinvite", data);
        assertNull(ServerInvite.parse("other", message));
        assertNull(ServerInvite.parse("BungeeCord", encode("Connect", data)));
        assertNull(ServerInvite.parse("BungeeCord", null));
        assertNull(ServerInvite.parse("BungeeCord", Arrays.copyOf(message, message.length - 1)));
        assertNull(ServerInvite.parse("BungeeCord", Arrays.copyOf(message, message.length + 1)));
    }

    @Test
    public void requiresExactlyTwoUuids() throws IOException {
        for (String data : Arrays.asList(player.toString(), player + ",", "invalid," + inviter,
                player + ",1-2-3-4-5", player + "," + inviter + ",extra")) {
            assertNull(ServerInvite.parse("BungeeCord", encode("serverinvite", data)));
        }
    }
}
