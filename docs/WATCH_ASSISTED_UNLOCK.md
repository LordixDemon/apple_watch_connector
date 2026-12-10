# Unlock Android with a paired Apple Watch

Watch unlock lets Android request a fresh proof from the paired Watch after a fingerprint fails. The owner must enable the feature. The Bridge APK and same-signature Companion provide the Android implementation. Interoperability checks used watchOS 10.1.1 (21S71). On the integration build, a paired Watch unlocked a OnePlus 12 twice after a failed fingerprint attempt.

## Setup

1. Use the privileged Bridge module, including its trust-agent and secure-settings permission allowlist, and a matching Companion. Connect an activated Watch in Companion. Set a passcode on the Watch, turn on wrist detection, put it on and unlock it. Android must have a primary screen-lock credential.
2. Open **My Watch → Unlock phone with Apple Watch → Open unlock settings**. Turn on the switch and complete Android's PIN, pattern or password prompt. Keep the Watch nearby while enrollment and the Bluetooth check run. A previously completed enrollment can be reused with the same Android installation, Keystore and paired IDS identities. Enabling records consent for this pair.
3. Use **Check Watch without unlocking** to run a fresh check. Lock Android normally and wake it. On a device configured for Android active unlock, an unrecognized fingerprint triggers a fresh attempt. After a phone restart, enter the primary credential once.
4. To turn the feature off, use the same switch. Bridge revokes trust and restores settings it applied. When available, the Watch's native **Lock Phone** action relocks Android and requires a new primary credential.

## Trust decision

Enrollment binds the signing key and completed Watch exchange to the pair, local IDS identity and peer IDS identity. The Bridge stores these records under its backup-excluded directory using Android Keystore AES-GCM, associated data and atomic file writes. The Class A setup message uses the paired Watch's IDS protection key. Unreadable completed enrollments require recovery; the setup flow will not overwrite them. A pending enrollment cannot authorize a grant.

Each attempt requires the active encrypted Watch ACL, a current Android user and connection epoch, an unexpired primary credential, a live Watch passcode-state read, and a new signed exchange proving possession of the enrolled secret. Only the current challenge can advance the grant. The fork verified that Watch build 21S71 enforces wrist and unlocked state before issuing this proof. Android relies on that Watch policy. It has no independent wrist sensor. The live passcode-state reply by itself never authorizes a grant.

Two controller RSSI samples from the current ACL must meet the proximity threshold. Signal strength is affected by placement and interference. **Bluetooth RSSI cannot securely measure distance or prevent relays.** Apple-compatible keyed Wi-Fi ranging was experimental in the fork and has no verified distance result.

The Android trust agent arms renewable eligibility while the phone is unlocked. A dismissing grant needs a new proof and proximity check. The Watch receives its success confirmation only after Android reports that this grant unlocked the phone. Secret rotation retains the proved previous secret for a lost confirmation. The native relock message has no challenge field. Bridge accepts it only on the current pair during the one-use relock window.

## Troubleshooting

- **Privilege required** — verify the Bridge is installed as a privileged system app with the module allowlist. An ordinary APK installation alone cannot provide the two privileged permissions.
- **Check failed** — verify the Watch has reconnected and is worn, unlocked and nearby. During enrollment, the Bridge also needs the authenticated peer Class A identity. Heavy startup sync can delay a reply beyond the attempt deadline.
- **After an upgrade** — consent stored by older builds without a pair binding requires enabling the switch again. Keep the original app data and Keystore to reuse its enrollment.
- **After Lock Phone or lockout** — use Android's primary credential. On supported Android versions the agent reads device-credential history to recover after a restart. A biometric result cannot clear this gate.
