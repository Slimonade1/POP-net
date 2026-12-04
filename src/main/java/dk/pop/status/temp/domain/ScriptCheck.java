package dk.pop.status.temp.domain;

import java.time.Instant;

public record ScriptCheck(long serviceId, String scriptKey, int intervalSeconds, boolean enabled,
                          String revision, Instant lastCheckedAt, Boolean lastExitOk, String lastMessage) {

    public boolean isDue(Instant now) {
        return enabled && (lastCheckedAt == null || !lastCheckedAt.plusSeconds(intervalSeconds).isAfter(now));
    }
}
