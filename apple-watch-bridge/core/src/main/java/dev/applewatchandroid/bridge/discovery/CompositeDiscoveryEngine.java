package dev.applewatchandroid.bridge.discovery;

import dev.applewatchandroid.bridge.spi.DiscoveryMatcher;
import dev.applewatchandroid.bridge.spi.PairingStrategyId;
import dev.applewatchandroid.bridge.spi.StrategyPolicy;
import dev.applewatchandroid.bridge.spi.WatchAdvertisedProfile;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Priority-ordered composite discovery router across all enabled {@link DiscoveryMatcher}
 * plugins. Guarantees that higher-priority strategies (Strategy 4 = 100) take precedence
 * over lower-priority experimental strategies (S3 = 30, S2 = 20, S1 = 10) and isolates
 * session-local selection tokens.
 */
public final class CompositeDiscoveryEngine<R, T> {
    private static final long SELECTION_TTL_MS = 5_000L;
    private static final int MAX_PEERS = 8;
    private static final int MAX_CLAIMS = 64;

    private record Entry<T>(String token, WatchAdvertisedProfile<T> profile, long seenAtMs) {}

    private record PriorityClaim(int priority, long seenAtMs) {}

    private final List<DiscoveryMatcher<R, T>> matchers;
    private final Map<String, Entry<T>> peers = new LinkedHashMap<>();
    private final Map<String, PriorityClaim> claims = new LinkedHashMap<>();
    private final Map<Integer, PriorityClaim> advertisingIdClaims = new LinkedHashMap<>();

    public CompositeDiscoveryEngine(StrategyPolicy policy, List<DiscoveryMatcher<R, T>> allMatchers) {
        if (policy == null || allMatchers == null) {
            throw new IllegalArgumentException("CompositeDiscoveryEngine requires policy and matchers");
        }
        List<DiscoveryMatcher<R, T>> enabled = new ArrayList<>();
        for (DiscoveryMatcher<R, T> matcher : allMatchers) {
            if (policy.allows(matcher.strategyId())) {
                enabled.add(matcher);
            }
        }
        enabled.sort(Comparator.comparingInt((DiscoveryMatcher<R, T> m) -> m.priority()).reversed());
        this.matchers = List.copyOf(enabled);
    }

    public List<PairingStrategyId> enabledMatcherStrategies() {
        List<PairingStrategyId> ids = new ArrayList<>(matchers.size());
        for (DiscoveryMatcher<R, T> m : matchers) {
            ids.add(m.strategyId());
        }
        return List.copyOf(ids);
    }

    /** Feeds one raw report through matchers in strict descending priority; first match wins. */
    public WatchAdvertisedProfile<T> accept(R report, long elapsedMs) {
        for (DiscoveryMatcher<R, T> matcher : matchers) {
            WatchAdvertisedProfile<T> match = matcher.accept(report, elapsedMs);
            if (match != null) {
                String key = match.privatePeerKey();
                int advId = match.advertisingIdentifier;
                if (isSupersededByHigherPriority(key, advId, matcher.priority(), elapsedMs)) {
                    match.close();
                    return null;
                }
                recordClaim(key, advId, matcher.priority(), elapsedMs);
                evictLowerPriorityMatchers(key, advId, matcher.priority(), elapsedMs);
                return match;
            }
        }
        return null;
    }

    /** Polls deferred/buffered candidates (e.g. legacy UUID-only peers after hold window). */
    public List<WatchAdvertisedProfile<T>> pollReady(long elapsedMs) {
        pruneExpiredClaims(elapsedMs);
        List<WatchAdvertisedProfile<T>> ready = new ArrayList<>();
        for (DiscoveryMatcher<R, T> matcher : matchers) {
            List<WatchAdvertisedProfile<T>> batch = matcher.pollReady(elapsedMs);
            if (batch != null && !batch.isEmpty()) {
                for (WatchAdvertisedProfile<T> profile : batch) {
                    if (profile == null) {
                        continue;
                    }
                    String key = profile.privatePeerKey();
                    int advId = profile.advertisingIdentifier;
                    if (isSupersededByHigherPriority(key, advId, matcher.priority(), elapsedMs)) {
                        profile.close();
                        continue;
                    }
                    recordClaim(key, advId, matcher.priority(), elapsedMs);
                    evictLowerPriorityMatchers(key, advId, matcher.priority(), elapsedMs);
                    ready.add(profile);
                }
            }
        }
        return ready;
    }

    /** Records an observed profile under an opaque session-local token without exposing MAC. */
    public String observeSelection(WatchAdvertisedProfile<T> profile, long nowMs) {
        if (profile == null) {
            throw new IllegalArgumentException("WatchAdvertisedProfile is required");
        }
        String key = profile.privatePeerKey();
        int advId = profile.advertisingIdentifier;
        int incomingPriority = profile.strategyId.discoveryPriority();
        Entry<T> old = peers.get(key);
        if (old != null
                && isFresh(old.seenAtMs(), nowMs)
                && old.profile().strategyId.discoveryPriority() > incomingPriority) {
            return old.token();
        }
        if (advId >= 0) {
            for (Entry<T> entry : peers.values()) {
                if (entry.profile().advertisingIdentifier == advId
                        && isFresh(entry.seenAtMs(), nowMs)
                        && entry.profile().strategyId.discoveryPriority() > incomingPriority) {
                    return entry.token();
                }
            }
        }
        String reusedToken = null;
        if (advId >= 0) {
            var it = peers.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Entry<T>> mapEntry = it.next();
                if (mapEntry.getKey().equals(key)) {
                    continue;
                }
                Entry<T> existing = mapEntry.getValue();
                if (existing.profile().advertisingIdentifier == advId) {
                    if (old == null && reusedToken == null) {
                        reusedToken = existing.token();
                    }
                    it.remove();
                    if (existing.profile() != profile) {
                        existing.profile().close();
                    }
                }
            }
        }
        if (old != null) {
            peers.remove(key);
            if (old.profile() != profile) {
                old.profile().close();
            }
        }
        String token = old != null
                ? old.token()
                : (reusedToken != null ? reusedToken : UUID.randomUUID().toString());
        if (peers.size() >= MAX_PEERS) {
            Entry<T> evicted = peers.remove(peers.keySet().iterator().next());
            if (evicted != null && evicted.profile() != profile) {
                evicted.profile().close();
            }
        }
        peers.put(key, new Entry<>(token, profile, nowMs));
        recordClaim(key, advId, incomingPriority, nowMs);
        evictLowerPriorityMatchers(key, advId, incomingPriority, nowMs);
        return token;
    }

    /** Resolves an opaque user-selected token if still within the 5-second freshness window. */
    public WatchAdvertisedProfile<T> select(String token, long nowMs) {
        if (token == null) {
            return null;
        }
        for (Entry<T> entry : peers.values()) {
            if (entry.token().equals(token) && isFresh(entry.seenAtMs(), nowMs)) {
                return entry.profile();
            }
        }
        return null;
    }

    public void reset() {
        for (DiscoveryMatcher<R, T> matcher : matchers) {
            matcher.reset();
        }
        for (Entry<T> entry : peers.values()) {
            entry.profile().close();
        }
        peers.clear();
        claims.clear();
        advertisingIdClaims.clear();
    }

    private static boolean isFresh(long seenAtMs, long elapsedMs) {
        return elapsedMs >= seenAtMs && elapsedMs - seenAtMs <= SELECTION_TTL_MS;
    }

    private void pruneExpiredClaims(long elapsedMs) {
        claims.entrySet().removeIf(e -> !isFresh(e.getValue().seenAtMs(), elapsedMs));
        advertisingIdClaims.entrySet().removeIf(e -> !isFresh(e.getValue().seenAtMs(), elapsedMs));
    }

    private boolean isSupersededByHigherPriority(String key, int advId, int priority, long elapsedMs) {
        pruneExpiredClaims(elapsedMs);
        PriorityClaim existingByKey = claims.get(key);
        if (existingByKey != null && existingByKey.priority() > priority) {
            return true;
        }
        if (advId >= 0) {
            PriorityClaim existingByAdvId = advertisingIdClaims.get(advId);
            if (existingByAdvId != null && existingByAdvId.priority() > priority) {
                return true;
            }
        }
        return false;
    }

    private void recordClaim(String key, int advId, int priority, long elapsedMs) {
        pruneExpiredClaims(elapsedMs);
        PriorityClaim existingByKey = claims.get(key);
        if (existingByKey == null || existingByKey.priority() <= priority) {
            claims.remove(key);
            claims.put(key, new PriorityClaim(priority, elapsedMs));
            if (claims.size() > MAX_CLAIMS) {
                claims.remove(claims.keySet().iterator().next());
            }
        }
        if (advId >= 0) {
            PriorityClaim existingByAdvId = advertisingIdClaims.get(advId);
            if (existingByAdvId == null || existingByAdvId.priority() <= priority) {
                advertisingIdClaims.remove(advId);
                advertisingIdClaims.put(advId, new PriorityClaim(priority, elapsedMs));
                if (advertisingIdClaims.size() > MAX_CLAIMS) {
                    advertisingIdClaims.remove(advertisingIdClaims.keySet().iterator().next());
                }
            }
        }
    }

    private void evictLowerPriorityMatchers(String key, int advId, int matchedPriority, long elapsedMs) {
        for (DiscoveryMatcher<R, T> m : matchers) {
            if (m.priority() < matchedPriority) {
                m.suppressHigherPriorityPeer(key, advId, elapsedMs);
            }
        }
    }
}
