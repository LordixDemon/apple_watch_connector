package dev.applewatchandroid.bridge;

/** Changes to an already linked timer. Phone edits win simultaneous changes. */
final class TimerMirrorDecision {
    enum Change {
        NONE,
        UNLINK,
        DELETE_WATCH,
        RESET_PHONE,
        PAUSE_WATCH,
        RESUME_WATCH,
        PAUSE_PHONE,
        START_PHONE,
        REPLACE_WATCH,
        REPLACE_PHONE
    }

    static Change decide(
            AndroidTimerPreferences.Timer previousPhone,
            NativeTimerIntentCodec.Timer previousWatch,
            AndroidTimerPreferences.Timer phone,
            NativeTimerIntentCodec.Timer watch) {
        if (phone == null || phone.state() == AndroidTimerPreferences.RESET)
            return watch == null ? Change.UNLINK : Change.DELETE_WATCH;
        if (watch == null || "stopped".equals(watch.state())) return Change.RESET_PHONE;
        boolean phoneChanged = !phone.revision().equals(previousPhone.revision());
        if (phoneChanged && phone.active()) {
            if (!phone.label().equals(previousPhone.label())
                    || phone.length() != previousPhone.length()
                    || phone.total() != previousPhone.total()
                    || phone.state() == AndroidTimerPreferences.RUNNING
                            && previousPhone.state() == AndroidTimerPreferences.RUNNING
                    || phone.state() == AndroidTimerPreferences.PAUSED
                            && previousPhone.state() == AndroidTimerPreferences.PAUSED
                            && Math.abs(phone.remaining() - previousPhone.remaining()) > 1000
                    || !active(watch)) return Change.REPLACE_WATCH;
            if (phone.state() == AndroidTimerPreferences.PAUSED && !"paused".equals(watch.state()))
                return Change.PAUSE_WATCH;
            if (phone.state() == AndroidTimerPreferences.RUNNING
                    && !"running".equals(watch.state())) return Change.RESUME_WATCH;
            return Change.NONE;
        }
        if (active(watch)) {
            if (!watch.label().equals(previousWatch.label())
                    || Math.abs(watch.duration() - previousWatch.duration()) > .01
                    || "paused".equals(watch.state())
                            && "paused".equals(previousWatch.state())
                            && Math.abs(watch.remaining() - previousWatch.remaining()) > 1)
                return Change.REPLACE_PHONE;
            if ("paused".equals(watch.state()) && phone.state() == AndroidTimerPreferences.RUNNING)
                return Change.PAUSE_PHONE;
            if ("running".equals(watch.state()) && phone.state() == AndroidTimerPreferences.PAUSED)
                return Change.START_PHONE;
            // A slower counterpart must not restart a timer that has already expired.
            if (!phone.active())
                return "running".equals(watch.state()) && "running".equals(previousWatch.state())
                        ? Change.NONE
                        : Change.REPLACE_PHONE;
        }
        return Change.NONE;
    }

    static boolean active(NativeTimerIntentCodec.Timer timer) {
        return timer.remaining() > 0
                && ("running".equals(timer.state()) || "paused".equals(timer.state()));
    }
}
