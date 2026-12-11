package pwt.litematica.printer.server.security;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks per-player action budget within each server tick to prevent packet flooding.
 */
public final class ActionRateLimiter {
    private final Map<UUID, Integer> usedThisTick = new ConcurrentHashMap<>();

    public boolean tryConsume(UUID playerId, int cost, int limit) {
        if (cost <= 0 || limit <= 0) {
            return false;
        }
        int current = usedThisTick.getOrDefault(playerId, 0);
        if (current + cost > limit) {
            return false;
        }
        usedThisTick.put(playerId, current + cost);
        return true;
    }

    public int getUsed(UUID playerId) {
        return usedThisTick.getOrDefault(playerId, 0);
    }

    public void resetTick() {
        usedThisTick.clear();
    }

    public void clearPlayer(UUID playerId) {
        usedThisTick.remove(playerId);
    }
}
