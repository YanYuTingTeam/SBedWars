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

import redis.clients.jedis.Connection;
import redis.clients.jedis.JedisPubSub;
import redis.clients.jedis.Pipeline;
import redis.clients.jedis.RedisClient;
import redis.clients.jedis.params.SetParams;

import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Redis I/O only. All game access goes through the main-thread executor. */
final class RedisManager implements AutoCloseable {
    private static final int TTL_SECONDS = 60;
    private static final int MAX_FAILURES = 60;
    private final RedisClient client;
    private final Logger logger;
    private final String address;
    private final Executor mainThread;
    private final Runnable resync;
    private final Function<MatchRequest, String> match;
    private final Consumer<MatchRequest> cancel;
    private final ScheduledExecutorService subscriber = Executors.newSingleThreadScheduledExecutor(
            task -> daemon(task, "BedWars-Redis-Subscriber"));
    // A single writer prevents a delayed HSET/DEL from overtaking newer room state.
    private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> daemon(task, "BedWars-Redis-Writer"));
    private final Set<String> registered = new HashSet<>();
    private Map<String, Map<String, String>> lastSnapshot = Collections.emptyMap();
    private volatile boolean closed;
    private volatile boolean subscribed;
    private volatile long generation;
    private Connection connection;
    private ScheduledFuture<?> attempt;
    private int failures;

    RedisManager(RedisClient client, Logger logger, String address, Executor mainThread,
                 Runnable resync, Function<MatchRequest, String> match, Consumer<MatchRequest> cancel) {
        this.client = client;
        this.logger = logger;
        this.address = address;
        this.mainThread = mainThread;
        this.resync = resync;
        this.match = match;
        this.cancel = cancel;
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    synchronized void reconnect() {
        if (closed) return;
        long id = ++generation;
        failures = 0;
        disconnect();
        attempt = subscriber.schedule(() -> subscribe(id), 0, TimeUnit.SECONDS);
    }

    private void disconnect() {
        subscribed = false;
        if (attempt != null) attempt.cancel(false);
        if (connection != null) {
            try {
                connection.forceDisconnect();
            } catch (IOException ex) {
                logger.warning("Redis disconnect failed: " + ex.getMessage());
            }
        }
    }

    private void subscribe(long id) {
        String reason = "subscription ended";
        try (Connection socket = client.getPool().getResource()) {
            synchronized (this) {
                if (closed || id != generation) return;
                connection = socket;
            }
            JedisPubSub listener = new JedisPubSub() {
                @Override
                public void onSubscribe(String channel, int count) {
                    if (count != 2) return;
                    synchronized (RedisManager.this) {
                        if (closed || id != generation) return;
                        failures = 0;
                        subscribed = true;
                    }
                    logger.info("Redis match channels subscribed for " + address);
                    dispatch(id, resync);
                }

                @Override
                public void onMessage(String channel, String message) {
                    MatchRequest request = MatchRequest.parse(channel, message, address);
                    if (request == null || !active(id)) return;
                    if (request.requestId == null) {
                        dispatch(id, () -> match.apply(request));
                    } else {
                        submit(() -> prepare(id, request));
                    }
                }
            };
            try {
                listener.proceed(socket, MatchRequest.MATCH, MatchRequest.PREPARE);
            } finally {
                synchronized (this) {
                    connection = null;
                }
            }
        } catch (RuntimeException ex) {
            reason = ex.getMessage();
        } finally {
            synchronized (this) {
                if (!closed && id == generation) {
                    subscribed = false;
                    // Stop advertising rooms that cannot acknowledge new transfers.
                    submit(() -> writeRooms(Collections.emptyMap(), true));
                    if (++failures < MAX_FAILURES) {
                        logger.warning("Redis subscription failed (" + failures + "/" + MAX_FAILURES + "): " + reason);
                        long next = ++generation;
                        attempt = subscriber.schedule(() -> subscribe(next), 3, TimeUnit.SECONDS);
                    } else {
                        logger.severe("Redis retries exhausted. Use /bw redisconnect to retry.");
                    }
                }
            }
        }
    }

    private boolean active(long id) {
        return !closed && subscribed && generation == id;
    }

    private void dispatch(long id, Runnable action) {
        if (!active(id)) return;
        mainThread.execute(() -> {
            if (active(id)) action.run();
        });
    }

    private synchronized void submit(Runnable work) {
        if (closed) return;
        writer.execute(() -> {
            if (closed) return;
            try {
                work.run();
            } catch (RuntimeException ex) {
                if (!closed) logger.warning("Redis operation failed: " + ex.getMessage());
            }
        });
    }

    private void prepare(long id, MatchRequest request) {
        if (!active(id)) return;
        String key = MatchRequest.PREPARE + ":" + request.requestId;
        long start = System.nanoTime();
        long ttl = client.pttl(key);
        if (ttl <= 0 || !"waiting".equals(client.get(key))) return;
        long deadline = start + TimeUnit.MILLISECONDS.toNanos(ttl);
        dispatch(id, () -> {
            if (System.nanoTime() >= deadline) return;
            String reply;
            try {
                reply = match.apply(request);
            } catch (RuntimeException ex) {
                logger.log(Level.WARNING, "Could not prepare match for " + request.playerId, ex);
                reply = MatchRequest.UNAVAILABLE;
            }
            String result = reply;
            submit(() -> sendReply(id, request, key, result, deadline));
        });
    }

    private void sendReply(long id, MatchRequest request, String key, String reply, long deadline) {
        boolean sent = false;
        try {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (active(id) && remaining > 0) {
                sent = "OK".equals(client.set(key, reply, SetParams.setParams().xx().px(remaining)));
            }
        } finally {
            if (!sent && !closed && request.accepted(false).equals(reply)) {
                mainThread.execute(() -> {
                    if (!closed) cancel.accept(request);
                });
            }
        }
    }

    void publish(Map<String, Map<String, String>> rooms, boolean refresh) {
        long id = generation;
        if (active(id)) submit(() -> {
            if (active(id)) writeRooms(rooms, refresh);
        });
    }

    private void writeRooms(Map<String, Map<String, String>> rooms, boolean refresh) {
        if (rooms.isEmpty() && registered.isEmpty()) return;
        Set<String> removed = new HashSet<>(registered);
        removed.removeAll(rooms.keySet());
        try (Pipeline pipeline = client.pipelined()) {
            if (!removed.isEmpty()) pipeline.del(removed.toArray(new String[0]));
            for (Map.Entry<String, Map<String, String>> room : rooms.entrySet()) {
                String key = room.getKey();
                if (!refresh && room.getValue().equals(lastSnapshot.get(key))) continue;
                registered.add(key);
                Map<String, String> values = new HashMap<>(room.getValue());
                values.put("updatedAt", Long.toString(System.currentTimeMillis() / 1000));
                pipeline.hset(key, values);
                pipeline.expire(key, TTL_SECONDS);
            }
            pipeline.sync();
            registered.removeAll(removed);
            lastSnapshot = rooms;
        } catch (RuntimeException ex) {
            lastSnapshot = Collections.emptyMap();
            throw ex;
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            disconnect();
            subscriber.shutdownNow();
            writer.execute(() -> {
                try {
                    writeRooms(Collections.emptyMap(), true);
                } catch (RuntimeException ex) {
                    logger.warning("Redis cleanup failed, rooms will expire: " + ex.getMessage());
                } finally {
                    client.close();
                }
            });
            writer.shutdown();
        }
        try {
            if (!writer.awaitTermination(3, TimeUnit.SECONDS)) {
                logger.warning("Redis cleanup still pending after 3 seconds");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }
}
