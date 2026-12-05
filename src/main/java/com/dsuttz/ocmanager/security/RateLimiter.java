package com.dsuttz.ocmanager.security;

import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Sliding-window limit per caller (IP). In memory: resets on restart, which is fine for one instance. */
@Component
public class RateLimiter {
    private static final int LIMIT = 10;
    private static final long WINDOW_MS = 60_000;
    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    public boolean allow(String caller) {
        long now = System.currentTimeMillis();
        Deque<Long> q = hits.computeIfAbsent(caller, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && now - q.peekFirst() > WINDOW_MS) q.pollFirst();
            if (q.size() >= LIMIT) return false;
            q.addLast(now);
        }
        if (hits.size() > 10_000) hits.entrySet().removeIf(e -> e.getValue().isEmpty());
        return true;
    }
}
