package dev.applewatchandroid.bridge;

import java.util.HashSet;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

public final class NotificationRelayPolicyTest {
    @Test public void unknownApplicationsAreForwardedWithoutNameGuessing() {
        var policy = new NotificationRelayPolicy(true, Set.of());
        assertTrue(policy.allows("org.example.messenger"));
        assertTrue(policy.allows("com.example.bank"));
        assertFalse(policy.allows("android"));
        assertFalse(policy.allows(null));
    }
    @Test public void disablingIsExactAndGlobalPauseWins() {
        var policy = new NotificationRelayPolicy(true, Set.of("org.example.chat"));
        assertFalse(policy.allows("org.example.chat"));
        assertTrue(policy.allows("org.example.chat.beta"));
        assertFalse(new NotificationRelayPolicy(false, Set.of()).allows("org.example.chat.beta"));
    }
    @Test public void policyCannotBeChangedByMutatingItsInput() {
        var blocked = new HashSet<String>();
        var policy = new NotificationRelayPolicy(true, blocked);
        blocked.add("org.example.chat");
        assertTrue(policy.allows("org.example.chat"));
    }
    @Test public void invalidAndOversizedPoliciesAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new NotificationRelayPolicy(true, Set.of("bad\npackage")));
        var blocked = new HashSet<String>();
        for (int i = 0; i <= NotificationRelayPolicy.MAX_APPS; i++) blocked.add("org.example.app" + i);
        assertThrows(IllegalArgumentException.class, () -> new NotificationRelayPolicy(true, blocked));
    }
    @Test public void onlyWhenScreenOffSuppressesWhilePhoneInteractiveUnlocked() {
        var policy = new NotificationRelayPolicy(true, Set.of(), true);
        assertTrue(policy.onlyWhenScreenOff());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.SKIP, policy.screenOnMode());
        assertFalse(policy.shouldDeliverQuietlyWhenUnlocked(true));
        assertFalse(policy.allows("org.example.chat", true));
        assertTrue(policy.allows("org.example.chat", false));

        var always = new NotificationRelayPolicy(true, Set.of(), false);
        assertFalse(always.onlyWhenScreenOff());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.ALWAYS, always.screenOnMode());
        assertTrue(always.allows("org.example.chat", true));
        assertFalse(always.shouldDeliverQuietlyWhenUnlocked(true));
    }

    @Test public void threeModeScreenOnPolicyHandlesAlwaysDeliverQuietlyAndSkip() {
        var always = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.ALWAYS, true);
        assertEquals(0, NotificationRelayPolicy.ScreenOnMode.ALWAYS.code());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.ALWAYS, NotificationRelayPolicy.ScreenOnMode.fromCode(0));
        assertFalse(always.onlyWhenScreenOff());
        assertTrue(always.allows("org.example.chat", true));
        assertFalse(always.shouldDeliverQuietlyWhenUnlocked(true));

        var quiet = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY, false);
        assertEquals(1, NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY.code());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY, NotificationRelayPolicy.ScreenOnMode.fromCode(1));
        assertFalse(quiet.onlyWhenScreenOff());
        assertFalse(quiet.includeImages());
        assertTrue(quiet.allows("org.example.chat", true));
        assertTrue(quiet.allows("org.example.chat", false));
        assertTrue(quiet.shouldDeliverQuietlyWhenUnlocked(true));
        assertFalse(quiet.shouldDeliverQuietlyWhenUnlocked(false));

        var skip = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.SKIP, true);
        assertEquals(2, NotificationRelayPolicy.ScreenOnMode.SKIP.code());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.SKIP, NotificationRelayPolicy.ScreenOnMode.fromCode(2));
        assertTrue(skip.onlyWhenScreenOff());
        assertFalse(skip.allows("org.example.chat", true));
        assertTrue(skip.allows("org.example.chat", false));
        assertFalse(skip.shouldDeliverQuietlyWhenUnlocked(true));

        assertThrows(IllegalArgumentException.class, () -> NotificationRelayPolicy.ScreenOnMode.fromCode(-1));
        assertThrows(IllegalArgumentException.class, () -> NotificationRelayPolicy.ScreenOnMode.fromCode(3));
        assertThrows(IllegalArgumentException.class, () -> new NotificationRelayPolicy(
                true, Set.of(), (NotificationRelayPolicy.ScreenOnMode) null, true));
    }

    @Test public void mirrorDndDefaultsToFalseAndPreservesAllPolicyFields() {
        assertFalse(new NotificationRelayPolicy(true, Set.of()).mirrorDnd());
        assertFalse(new NotificationRelayPolicy(true, Set.of(), true).mirrorDnd());
        assertFalse(new NotificationRelayPolicy(true, Set.of(), false, false).mirrorDnd());
        assertFalse(new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY, true).mirrorDnd());

        var mirroring = new NotificationRelayPolicy(
                true,
                Set.of("org.example.blocked"),
                NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY,
                false,
                true);
        assertTrue(mirroring.mirrorDnd());
        assertFalse(mirroring.includeImages());
        assertEquals(NotificationRelayPolicy.ScreenOnMode.DELIVER_QUIETLY, mirroring.screenOnMode());
        assertFalse(mirroring.allows("org.example.blocked"));
        assertTrue(mirroring.allows("org.example.chat"));

        var notMirroring = new NotificationRelayPolicy(
                true, Set.of(), NotificationRelayPolicy.ScreenOnMode.ALWAYS, true, false);
        assertFalse(notMirroring.mirrorDnd());
    }
}
