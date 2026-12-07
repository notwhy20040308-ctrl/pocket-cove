package com.lumi.agentpocket;

import java.util.HashSet;
import java.util.Set;

final class StreamRouteRecovery {
    private final Set<String> attempted = new HashSet<>();
    private final Set<String> rejected = new HashSet<>();
    private String previousFailure;
    private int consecutiveFailures;
    private int backoffMs = 1200;

    boolean eligible(String route) {
        return !attempted.contains(route) && !rejected.contains(route);
    }

    boolean rejected(String route) {
        return rejected.contains(route);
    }

    void reject(String route) {
        rejected.add(route);
    }

    void nextRound() {
        if (!attempted.isEmpty()) rejected.clear();
        attempted.clear();
    }

    void healthy() {
        attempted.clear();
        rejected.clear();
        previousFailure = null;
        consecutiveFailures = 0;
        backoffMs = 1200;
    }

    // Only delivered events or heartbeats prove liveness. Repeated 200/EOF
    // responses must share the same failure budget as failed handshakes.
    int retryDelay(String route, boolean sustained) {
        if (sustained) {
            healthy();
            return 350;
        }
        consecutiveFailures = route.equals(previousFailure) ? consecutiveFailures + 1 : 1;
        previousFailure = route;
        if (consecutiveFailures < 3) return 550;
        attempted.add(route);
        previousFailure = null;
        int delay = backoffMs;
        backoffMs = Math.min(backoffMs * 2, 6000);
        return delay;
    }
}
