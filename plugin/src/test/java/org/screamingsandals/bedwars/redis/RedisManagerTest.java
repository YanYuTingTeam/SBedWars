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

import org.junit.Assume;
import org.junit.Test;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.params.SetParams;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

import static org.junit.Assert.*;

/** Set SBW_TEST_REDIS_PORT to a disposable local Redis instance to run this test. */
public class RedisManagerTest {
    private final BlockingQueue<Runnable> main = new LinkedBlockingQueue<>();

    private void tick() throws InterruptedException {
        Runnable work = main.poll(4, TimeUnit.SECONDS);
        assertNotNull("No callback received", work);
        work.run();
    }

    private void await(BooleanSupplier condition) throws InterruptedException {
        long finish = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean()) {
            assertTrue("Redis state timed out", System.nanoTime() < finish);
            Thread.sleep(10);
        }
    }

    @Test
    public void matchesAndRestoresRooms() throws Exception {
        String port = System.getenv("SBW_TEST_REDIS_PORT");
        Assume.assumeNotNull(port);
        int redisPort = Integer.parseInt(port);
        String address = "127.0.0.1:25565";
        String name = "Arena-" + UUID.randomUUID();
        String key = "bedwars:44:" + address + ":" + name;
        String legacy = UUID.randomUUID() + ",44," + name + "," + address;
        Map<String, String> state = new HashMap<>();
        state.put("state", "WAITING");
        state.put("playerCount", "1");
        state.put("maxPlayers", "16");
        Map<String, Map<String, String>> rooms = Collections.singletonMap(key, state);
        AtomicInteger matches = new AtomicInteger();
        AtomicInteger cancelled = new AtomicInteger();
        try (RedisClient peer = RedisClient.builder().hostAndPort("127.0.0.1", redisPort).build()) {
            RedisClient client = RedisClient.builder().hostAndPort("127.0.0.1", redisPort).build();
            try (RedisManager redis = new RedisManager(client, Logger.getAnonymousLogger(), address, main::add,
                    () -> {}, request -> {
                        matches.incrementAndGet();
                        return request.accepted(false);
                    }, request -> cancelled.incrementAndGet())) {
                redis.reconnect();
                tick();
                redis.publish(rooms, true);
                await(() -> peer.ttl(key) > 0);
                assertTrue(peer.ttl(key) <= 60);
                assertEquals("1", peer.hget(key, "playerCount"));
                assertNotNull(peer.hget(key, "updatedAt"));
                peer.del(key);
                redis.publish(rooms, true);
                await(() -> peer.ttl(key) > 0);
                assertEquals("WAITING", peer.hget(key, "state"));
                peer.publish(MatchRequest.MATCH, legacy);
                tick();
                assertEquals(1, matches.get());
                UUID id = UUID.randomUUID();
                String replyKey = MatchRequest.PREPARE + ":" + id;
                peer.set(replyKey, "waiting", SetParams.setParams().px(2000));
                peer.publish(MatchRequest.PREPARE, legacy + "," + id);
                tick();
                await(() -> "ready".equals(peer.get(replyKey)));
                assertTrue(peer.pttl(replyKey) > 0 && peer.pttl(replyKey) <= 2000);
                peer.del(replyKey);
                peer.publish(MatchRequest.PREPARE, legacy + "," + id);
                peer.publish(MatchRequest.PREPARE, legacy + "," + UUID.randomUUID());
                redis.publish(Collections.emptyMap(), false);
                await(() -> !peer.exists(key));
                assertEquals(2, matches.get());
                assertTrue(main.isEmpty());
                // The caller times out between the main-thread registration and the reply.
                peer.set(replyKey, "waiting", SetParams.setParams().px(2000));
                peer.publish(MatchRequest.PREPARE, legacy + "," + id);
                Runnable prepare = main.poll(2, TimeUnit.SECONDS);
                assertNotNull(prepare);
                peer.del(replyKey);
                prepare.run();
                tick();
                assertEquals(1, cancelled.get());
                assertFalse(peer.exists(replyKey));
                String ticketed = legacy + "," + id + "," + UUID.randomUUID() + "," + legacy.split(",")[0];
                peer.set(replyKey, "waiting", SetParams.setParams().px(2000));
                peer.publish(MatchRequest.PREPARE, ticketed);
                tick();
                await(() -> "reserved".equals(peer.get(replyKey)));
                peer.set(replyKey, "waiting", SetParams.setParams().px(2000));
                peer.publish(MatchRequest.PREPARE, ticketed);
                prepare = main.poll(2, TimeUnit.SECONDS);
                assertNotNull(prepare);
                peer.del(replyKey);
                prepare.run();
                tick();
                assertEquals(2, cancelled.get());
                assertFalse(peer.exists(replyKey));
                redis.reconnect();
                tick();
                redis.publish(rooms, true);
                await(() -> peer.exists(key));
                redis.publish(Collections.emptyMap(), false);
                redis.publish(rooms, false);
                peer.publish(MatchRequest.MATCH, legacy);
                tick();
                assertEquals(6, matches.get());
            }
            assertFalse(peer.exists(key));
        }
    }
}
