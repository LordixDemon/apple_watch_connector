package dev.applewatchandroid.bridge;

/** Application commands cannot replay setup or smuggle another stdin line. */
final class OperationalCommandPolicy {
    private static final int MAX_COMMAND = 180_000;
    static boolean isAllowed(String command) {
        if (command == null || command.length() > MAX_COMMAND) return false;
        String line = command.stripTrailing();
        if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0 || line.indexOf('\0') >= 0) return false;
        if (line.startsWith(NativeAutoUnlockWire.SEALED_PREFLIGHT)) {
            try { java.util.Arrays.fill(NativeAutoUnlockWire.sealedPayload(line), (byte) 0); return true; }
            catch (IllegalArgumentException invalid) { return false; }
        }
        if (line.equals(WatchUnlockSession.WAKE_COMMAND)) return true;
        if (line.equals(NativePairedUnlockStatus.COMMAND)) return true;
        if (line.startsWith(NativePairedUnlockAction.COMMAND_SETUP_PROMPT)) {
            return NativePairedUnlockAction.allows(line);
        }
        if (line.startsWith(NativePhoneUnlocksWatch.COMMAND_PREFIX)) {
            byte[] payload = null;
            try {
                payload = NativePhoneUnlocksWatch.commandPayload(line);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            } finally {
                if (payload != null) java.util.Arrays.fill(payload, (byte) 0);
            }
        }
        if (line.startsWith(NativeAutoUnlockWire.KEY_REPLY)) {
            byte[] payload=null;
            try { payload=NativeAutoUnlockWire.keyReply(line);return true; }
            catch(IllegalArgumentException invalid) { return false; }
            finally { if(payload!=null)java.util.Arrays.fill(payload,(byte)0); }
        }
        if (line.startsWith(NativeAutoUnlockWire.PAIRING_STEP)) {
            byte[] payload=null;
            try { payload=NativeAutoUnlockWire.pairingStep(line);return true; }
            catch(IllegalArgumentException invalid) { return false; }
            finally { if(payload!=null)java.util.Arrays.fill(payload,(byte)0); }
        }
        if (WorldClockSourceIpc.COMMAND.equals(line)) return true;
        if (line.startsWith(AndroidAlarmCodec.COMMAND)
                || line.startsWith(AndroidTimerControlCodec.COMMAND)
                || line.startsWith(NativeAlarmIntentCodec.COMMAND)
                || line.startsWith(NativeTimerIntentCodec.COMMAND)
                || line.startsWith(NativeWorldClockCodec.COMMAND)) {
            try {
                if (line.startsWith(AndroidAlarmCodec.COMMAND)) AndroidAlarmCodec.parseCommand(line);
                else if (line.startsWith(AndroidTimerControlCodec.COMMAND)) AndroidTimerControlCodec.parse(line);
                else if (line.startsWith(NativeAlarmIntentCodec.COMMAND)) NativeAlarmIntentCodec.parseCommand(line);
                else if (line.startsWith(NativeTimerIntentCodec.COMMAND)) NativeTimerIntentCodec.parseCommand(line);
                else java.util.Arrays.fill(NativeWorldClockCodec.commandPayload(line, System.currentTimeMillis()), (byte) 0);
                return true;
            } catch (IllegalArgumentException invalid) { return false; }
        }
        if (SoftwareUpdateSession.allows(line)) return true;
        if (WeatherCompanionCatalog.COMMAND.equals(line)
                || WeatherCompanionCatalog.CALENDAR_ONLY_COMMAND.equals(line)
                || WeatherCompanionCatalog.DISABLE.equals(line)) return true;
        if (WatchAppCatalogCodec.isCommand(line)) return true;
        if (WatchStorageCodec.isCommand(line)) return true;
        if (WatchAccountsInfoCodec.isCommand(line)) return true;
        if (WatchAppPreferencesCodec.isCommand(line)) return true;
        if (NativeWeatherLocationsCodec.matchesCommand(line)) {
            try {
                NativeWeatherLocationsCodec.parseCommandCities(line);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        if (WatchAppInstallCodec.isCommand(line)) return true;
        if (WatchWalletSyncCodec.isCommand(line)) return true;
        if (line.equals("PING_WATCH")) return true;
        if (EventKitCalendarCommand.isCommand(line)) {
            try {
                EventKitCalendarCommand.parse(line);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        if (line.equals("REQUEST_REGISTRY")) return true;
        if (line.equals("REQUEST_DEVICE_ABOUT")) return true;
        if (line.equals(WifiNetworkSyncCodec.COMMAND)) return true;
        if (line.equals("REQUEST_FACE_COLLECTION")) return true;
        if (line.equals(NativeWatchReboot.COMMAND)) return true;
        if (line.equals(SysdiagnoseArchiveInventory.COMMAND)) return true;
        if (line.equals(SysdiagnoseCollection.COMMAND)) return true;
        if (PigmentPreferenceCommand.matches(line)) {
            try { PigmentPreferenceCommand.parse(line); return true; }
            catch (IllegalArgumentException invalid) { return false; }
        }
        if (MonogramPreferenceCommand.matches(line)) {
            try { MonogramPreferenceCommand.parse(line); return true; }
            catch (IllegalArgumentException invalid) { return false; }
        }
        if (ClockFaceDeltaCommand.matches(line)) {
            try { ClockFaceDeltaCommand.parse(line); return true; }
            catch (IllegalArgumentException invalid) { return false; }
        }
        if (line.startsWith(WatchSettingsCodec.COMMAND_PREFIX)) {
            try { WatchSettingsCodec.parseCommand(line); return true; }
            catch (IllegalArgumentException invalid) { return false; }
        }
        if (line.startsWith(NativeAddressBookSyncCodec.COMMAND)) {
            byte[] payload = null;
            try { payload = NativeAddressBookSyncCodec.commandPayload(line); return true; }
            catch (IllegalArgumentException invalid) { return false; }
            finally { if (payload != null) java.util.Arrays.fill(payload, (byte) 0); }
        }
        if (line.startsWith(NativeCallHistorySyncCodec.COMMAND)) {
            byte[] payload = null;
            try { payload = NativeCallHistorySyncCodec.commandPayload(line); return true; }
            catch (IllegalArgumentException invalid) { return false; }
            finally { if (payload != null) java.util.Arrays.fill(payload, (byte) 0); }
        }
        if (line.startsWith(NativeSmsRelayCodec.COMMAND)) {
            byte[] payload = null;
            try { payload = NativeSmsRelayCodec.commandPayload(line); return true; }
            catch (IllegalArgumentException invalid) { return false; }
            finally { if (payload != null) java.util.Arrays.fill(payload, (byte) 0); }
        }
        if (line.startsWith(NativeSmsOutgoingCodec.RESULT)) {
            byte[] payload = null;
            try { payload = NativeSmsOutgoingCodec.resultPayload(line); return true; }
            catch (IllegalArgumentException invalid) { return false; }
            finally { if (payload != null) java.util.Arrays.fill(payload, (byte) 0); }
        }
        if (line.startsWith(CallRelayCodec.SNAPSHOT)) {
            byte[] payload = null;
            try {
                payload = CallRelayCodec.commandPayload(line);
                CallRelayCodec.Snapshot.decode(payload);
                return true;
            }
            catch (IllegalArgumentException invalid) { return false; }
            finally { if (payload != null) java.util.Arrays.fill(payload, (byte) 0); }
        }
        if (line.startsWith("SET_ACTIVE_FACE:")) {
            return line.substring("SET_ACTIVE_FACE:".length()).matches("[A-Za-z0-9._-]{1,128}");
        }
        if (line.startsWith(NowPlayingCodec.SNAPSHOT) || line.startsWith(NowPlayingCodec.RESULT)) {
            try {
                boolean snapshot = line.startsWith(NowPlayingCodec.SNAPSHOT);
                byte[] payload = NowPlayingCodec.commandPayload(line, snapshot ? NowPlayingCodec.SNAPSHOT : NowPlayingCodec.RESULT);
                try { if (snapshot) NowPlayingCodec.State.decode(payload); else NowPlayingCodec.dictionary(payload); return true; }
                finally { java.util.Arrays.fill(payload, (byte) 0); }
            } catch (IllegalArgumentException invalid) { return false; }
        }
        if (line.startsWith("SEND_BULLETIN:")) {
            return line.substring("SEND_BULLETIN:".length()).matches("[A-Za-z0-9+/]+={0,2}");
        }
        if (line.startsWith("REMOVE_BULLETIN:")) {
            return line.substring("REMOVE_BULLETIN:".length()).matches("[A-Za-z0-9+/]+={0,2}");
        }
        if (line.startsWith("SEND_SECTION_INFO:")) {
            return line.substring("SEND_SECTION_INFO:".length()).matches("[A-Za-z0-9+/]+={0,2}");
        }
        if (line.startsWith(BulletinDistributorCodec.SETTINGS_COMMAND_PREFIX)) {
            try (var ignored = BulletinDistributorCodec.parseSettingsCommand(line)) {
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        if (line.startsWith(BulletinDistributorCodec.TEST_BULLETIN_COMMAND_PREFIX)) {
            try {
                BulletinDistributorCodec.parseTestBulletinCommand(line);
                return true;
            } catch (IllegalArgumentException invalid) {
                return false;
            }
        }
        return false;
    }
    static long reconnectDelayMs(int failures) {
        if (failures < 1) throw new IllegalArgumentException("Failure count must be positive");
        return failures == 1 ? 15_000L : failures == 2 ? 30_000L : 60_000L;
    }
}
