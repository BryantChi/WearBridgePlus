# Gotchas & Past Bugs

1. **GattCallback parameter naming**: The `onServicesDiscovered` lambda was named the same as the override method, causing infinite recursion (StackOverflowError). Renamed to `onServicesDiscoveredCallback`.

2. **Notification channel caching**: Android permanently caches channel settings. `deleteNotificationChannel()` + recreate with same ID does NOT reset vibration/importance. Must use new channel IDs (versioned).

3. **getBondedIPhone() device name**: The bonded iPhone may appear as "AncsBrid" (truncated) instead of "iPhone". Match multiple name patterns.

4. **iOS entitlements**: `com.apple.developer.bluetooth.peripheral` requires a paid Apple Developer account with proper provisioning. Can be removed — ANCS works without the companion app.

5. **Wear OS full-screen intent**: `setFullScreenIntent()` alone doesn't reliably launch activities on Wear OS. Also call `startActivity()` directly from the service.

6. **macOS `find` commands**: Avoid `find ~` on the home directory — triggers macOS privacy permission dialogs for Music, Desktop, Documents, etc.

7. **`setNotificationSilent()` kills heads-up overlays**: On Wear OS, calling `setNotificationSilent()` on a notification sets `sound=null` which prevents heads-up/overlay display even with IMPORTANCE_HIGH channels. Never use it — let channel settings handle sound, use direct Vibrator API for haptics. The one deliberate exception is the "call in progress" ongoing-activity notification (`showAsOngoingCall` in `AncsService`, ANCS category 12): the call was just answered on the iPhone, so no heads-up is wanted there. For quiet delivery use the LOW `quiet` channel.

8. **`USE_FULL_SCREEN_INTENT` permission**: On Android 14+ (API 34), this is a special app-op that must be explicitly granted: `adb shell appops set <pkg> USE_FULL_SCREEN_INTENT allow`. Without it, full-screen intents are silently rejected.

9. **Telecom self-managed ConnectionService**: Self-managed calls do NOT use the system's InCallService UI. The app must handle its own call UI. Only `CallProvider` connections (like the native dialer) get the system call screen. Our self-managed connection still gets priority over the charging screen though.

10. **GATT writes trigger system haptics**: During attribute fetching, GATT characteristic writes trigger system haptic feedback on Wear OS. This caused constant vibration on reconnect when pre-existing notifications triggered attribute fetches. Upstream fixed it by never reading pre-existing notifications. Since 1.0.9 they are read again to find missed messages; the Orbit fork saw no vibration from writes on Pixel Watch 3 (only from posting). On Xiaomi Watch 5, 9 of 10 SysUI vibrations in the 2026-12-29 record came 0-3.5 s after a post, so reading is probably not the cause; one had no matching post.

11. **Notification channel sound for overlays**: Channels must have a sound set (even the default `notification_sound`) for heads-up overlays to trigger. Channels with `setSound(null, null)` won't show overlays regardless of importance level.

12. **Double ANCS subscription on rediscovery**: When `discoverServices()` is called again (e.g., to find the companion service), the `onServicesDiscovered` callback must check if ANCS is already subscribed to avoid re-subscribing and resetting the session.

13. **Every message needs a group that has a summary**: without a group, Android auto-groups from the second message on and adds `SILENT` before it alerts. With a group but no summary, Android 16 waits 3 s, force-groups it (`Aggregate_AlertingSection`, `GroupHelper.isGroupChildWithoutSummary`) and posts it again; Xiaomi Watch 5 then alerts a second time (1.0.10). So from Android 16 on all messages share one group with our own summary (`MessageGroup`): posted once, before the message, never updated. Older versions do not force-group and keep one group per message. **Cancelling a summary also cancels every message in its group, even ones still queued in the system** (`cancelGroupChildrenLocked`), and `activeNotifications` lags behind both `notify` and `cancel` until the system's main thread has handled them: about 10 ms on the emulator, but `Slow delivery` in the watch logs reached 1.0, 1.06 and 1.51 s (never 2 s in about 195 minutes). **A summary left alone is force-grouped after 3 s too and loses `FLAG_GROUP_SUMMARY`** (`convertSummaryToNotificationLocked`); updating it does not bring the flag back, it must be cancelled first. So never decide on the spot whether the summary is alone: everything that may remove a message (post, REMOVED, swipe via `deleteIntent`, service start, `MainActivity.onResume`/`onStop` because opening a message tells the app nothing, changing the vibration because that deletes channels with their messages) calls `checkLater()`. It looks 1 s after a removal but not before 2 s after a post (`PROCESSED_MS`), never cancels while the summary itself is not listed yet, and looks again while the answer may still be stale. Do not shorten the 2 s: at 1 s, in tests with a simulated lag (never seen on the watch), the first message in an empty list was lost whenever the system lagged longer. Known limit: a lag above 2 s while the last message is being cleared leaves an empty card until the next change. The Wear OS 6 emulator log shows the forced grouping, the converted summary (`notification_autogrouped`, `notification_summary_converted`) and the short lag; the children cancelled with the summary, the flag that does not come back and the `SILENT` added without a group are from the AOSP source only. Do not go back to one group per message or per app: 6 small groups trigger another rule (`AUTOGROUP_SPARSE_GROUPS_AT_COUNT`). Xiaomi's notification centre stacks everything from one app into one card (+N) whatever the group. The unlisted card (994) is in the same group but does not count as a message when deciding whether the summary is alone.

14. **Samsung One UI Watch overlay needs MessagingStyle**: Samsung's heads-up overlay only shows message body for `MessagingStyle` notifications. `BigTextStyle` shows content in the notification list but NOT in the overlay popup. Always use `MessagingStyle` for message-type notifications.

15. **Multi-watch ANCS prioritization**: When multiple watches are bonded to the same iPhone, ANCS uses last-in-first-get — the watch that subscribed to Notification Source most recently receives events. Only one watch active at a time.

16. **ANCS doesn't send REMOVE when call is answered**: When an incoming call is answered on iPhone, ANCS sends a MODIFIED event (EventID=1), not REMOVED. REMOVED only comes when the call fully ends. The call overlay must handle MODIFIED to transition to "Active on iPhone" state, otherwise it stays showing "Incoming Call" for the entire call duration.

17. **Telecom is optional on Wear OS**: Some watches (OnePlus Watch 2) don't ship `android.software.telecom`; `registerPhoneAccount` throws `UnsupportedOperationException` and crashed the service on start. Guard with `hasSystemFeature(FEATURE_TELECOM)`; calls fall back to `IncomingCallActivity` + CallStyle notification.

18. **A Bluetooth restart leaves a dead `BluetoothGatt` with no callback**: Toggle, stack crash or OTA reboot kills every GATT client without `onConnectionStateChange`, so state stayed `Connecting` and `reconnect()` skipped as "already connecting". Listen to `ACTION_STATE_CHANGED`: reset on TURNING_OFF/OFF, reconnect on ON (falling back to the bonded iPhone, since a service started with Bluetooth off never set a target).

19. **ANCS attribute tuples split anywhere across GATT packets**: The parser must not start a tuple until ID + 2-byte length are buffered. JVM unit tests need `unitTests.isReturnDefaultValues = true`, or `android.util.Log` throws and every parser test fails before asserting (this hid the bug).

20. **`onResume` must not restart the service**: starting `AncsService` on every resume undid the user's Disconnect. `MainActivity` only starts it again when the missing permissions changed.

21. **A UTF-8 character can straddle the ANCS length limit**: decoding the raw bytes leaves a `U+FFFD` at the end of long Chinese or emoji text. Cut on a character boundary first (`Utf8.kt`).

22. **`verify-apk.sh` can check a stale APK**: if lint fails, Gradle stops before the release APK is rebuilt. Delete the old APK first.

23. **Only one GATT write may be in flight**: a second write is rejected on the spot with no callback. "Decline with message" sends two in a row, so the quick reply was lost every time. Go through `retryWrite` in `AncsService`.

24. **A notification can go stale while it is being read**: attributes and the app name each take a round trip. Check `isStale(queued)` after every suspension point before posting, or cleared messages appear and ended calls ring again.

25. **A bonded iPhone may not offer ANCS** (rebooted and still locked, or Share System Notifications off). Reset `reconnectDelay` only once ANCS is subscribed, never on link-up, or it reconnects every 2 s forever. `onServiceChanged` triggers discovery when ANCS appears.

26. **Health Services missing = `CancellationException`**: the library throws it when the service cannot be bound, which silently ends the coroutine. Always call through `healthCall { }`.

27. **`ActiveDurationCheckpoint.activeDuration` is not the current duration**: it is the value at the last start/pause. Add the time since the checkpoint while active (`activeMillis()`).

28. **Passive monitoring keeps one registration per app**: registering replaces the previous one, and a reboot forgets it. `BackgroundRecording` always sends every enabled item.

29. **`produceState`/`LaunchedEffect` keep running after the crown is pressed**: the composition survives in the background, so sensors stay on. Wrap collection in `repeatOnLifecycle(STARTED)`.

30. **Never start the health foreground service without a sensor permission**: Android 14+ throws, and stopping before `startForeground` crashes the app too. `WorkoutService.start` checks first.

31. **A bonded iPhone may be BR/EDR only** (paired from the watch's system Bluetooth settings; `[BR/EDR]` in `dumpsys bluetooth_manager`). ANCS needs a BLE bond, and `connectGatt(autoConnect = true)` never times out, so the app stayed in Connecting forever with no way to the pairing screen. `PairedIPhone.find()` skips `DEVICE_TYPE_CLASSIC`, and Connecting always offers a stop button.

32. **Bond before writing the ANCS CCCDs, even when ANCS is already visible**: Xiaomi Watch 5 (`vendor/vela` stack) answers an unencrypted CCCD write with a plain status 1 and never starts pairing, unlike stacks that react to status 5/15. The `BOND_BONDED` broadcast may name the iPhone's identity address instead of the random one we connected to.

33. **The background advertiser must not run before the first pairing**: the iPhone links into it, is ignored as unbonded, and stays linked, so the pairing screen never sees it.

34. **`createBond()` picks the transport from the address type**: `getRemoteDevice()` and `BluetoothGattServerCallback` always hand out `ADDRESS_TYPE_PUBLIC`, so an unbonded iPhone (random address) was paired over BR/EDR on Xiaomi Watch 5: connecting works, then the bond fails after 5.12 s (page timeout) and iOS never asks. Use `getRemoteLeDevice(address, ADDRESS_TYPE_RANDOM)` (`withAddressType`). In AOSP 16 that takes the `create_bond_le` path. `createBond(int)` is a system API: not used.

35. **Remember the address the iPhone was paired under, even when the bond list no longer shows it**: after a Bluetooth restart on Xiaomi Watch 5 the LE entry disappears. The bond is filed under the iPhone's fixed address as `DUAL`, without a name, and `bondState` of the saved address says NONE. The fixed address itself never leads to ANCS, but reaching out to it is still useful: with no other link up it connects and reveals the current address (gotcha 40). 1.0.6 took this for a removed pairing and forgot the iPhone; after an update it is found again by name, or as the only BLE bond that is not a headset or keyboard (`PairedIPhone.find`). `PairedIPhone.saved` keeps it while any BLE bond exists; never call `createBond()` because of that NONE. `getIdentityAddressWithType()` needs `BLUETOOTH_PRIVILEGED`. The bonded list is empty while Bluetooth is off, so only then trust the saved address alone.

36. **One GATT server per process** (`AncsApplication.advertiser`): every open server gets every incoming link and keeps it alive. Close it when pairing fails, but not between the iPhone linking in and `ACTION_CONNECT`. Inside `callbackFlow`, a bare `close()` closes the flow, not the server.

37. **The Bluetooth stack may never answer `connectGatt`**: Xiaomi Watch 5 runs out of connection IDs (`conn_id=-1`), and then neither success nor failure arrives. A direct connect gives up after 40 s (`connectTimeout`) and asks the user to restart Bluetooth; `autoConnect` waits forever by design.

38. **A bond can move to another address halfway through**: Xiaomi Watch 5 ends the bond on the random address (`BONDING -> NONE`, exactly what a refusal looks like) and carries on under another random address, plus a BR/EDR bond from CTKD (cross-transport key derivation) that finishes first. `onBonding` records the new address (`movedTo`); a failure on the old one waits 2 s for such a move and 10 s for its result. Dropping the link in between breaks the bond. Only a non-`CLASSIC` device is adopted, and it is saved at once. The existing link is used to subscribe (worked on hardware in 1.0.2); only after 20 s without a session is the new address opened. Connect that new `BluetoothGatt` before closing the old one, or the link drops with its last user.

39. **The iPhone does come back by itself, if the watch takes it over**: with ANCS solicitation in the advertisement it links in within about 2 s. Up to 1.0.6 the link was ignored or answered over a useless address, which looked like "advertising does not bring it back". `IPhoneWaiter` therefore relies on advertising; reaching out is a backup, 3 times per absence at most (gotcha 43). Any user-triggered reconnect must change the screen at once.

40. **After a Bluetooth restart the stack may call the iPhone by an address the app has never seen** (Xiaomi Watch 5, confirmed 2026-12-28). The iPhone links in under it; the saved address still connects, but MTU and discovery never get an answer. Never accept an unknown address as it is: anyone nearby can link in. The proof is to reach out to the saved address and read the `ACL_CONNECTED` broadcast that comes with the link: the stack finds the iPhone by its bond key, and the broadcast names the current address (`LinkWatcher`; not used when two devices link at once). The last two addresses are remembered. Pairing with an incoming address stays limited to 2 minutes after the user tapped Reconnect. An accepted ANCS subscription is no proof of pairing: a real iPhone refuses an unpaired watch, but a fake one can accept.

41. **The bond list calls every address public**: on Xiaomi Watch 5 the listed address is a random one, and connecting to it as public never gets an answer (the main cause of the 1.0.6 failures). Mark it with `withAddressType`, but only there (`isXiaomiWatch5`, by model): in AOSP `btif_gattc_open_impl` an explicit RANDOM overrides the stored type, and a public address can start with the same two bits.

42. **Release builds strip `Log.v/d/i/w`**, so a user's connection problem leaves nothing in Logcat. Record the step in `Diagnostics` with a numeric code (`kindCode`, GATT status, advertise error); codes are `Int` only, so no content can slip in.

43. **Unanswered connection attempts wedge the Bluetooth stack**: on Xiaomi Watch 5 about 6 attempts in a row that time out (10 s each; there is no working `autoConnect`) leave `connectGatt` and advertising without any callback until the watch reboots. Never retry on a timer without a limit. A link that drops 7-40 ms after connecting is normal there: `retryAtOnce` tries again after 0.5 s, 3 times at most.

44. **iPhone Mirroring on a Mac makes pairing look broken**: the iPhone's own screen is off, so iOS forces passive scans (`Forcing passive scans based on screen state` in the bluetoothd log), never asks for the scan response that holds the watch's name, and Settings lists nothing. The prompt to allow notifications also needs the screen on, at the home screen or in Settings; until it is answered the subscription succeeds but nothing arrives. Allowing it takes effect on the existing link. Taking these symptoms for limits of the watch led to three needless workarounds (nRF Connect, pairing over classic Bluetooth first, dropping the link after pairing). The normal advertisement is listed within about 2 s. Only the entry under My Devices does not work: it uses classic Bluetooth, and Xiaomi Watch 5 drops incoming classic links within about 20 ms.

45. **While the iPhone is linked, a request under another of its addresses is swallowed** (Xiaomi Watch 5): no callback ever comes, not even after that link ends, and cancelling the request also cuts the good link. End the existing link first and wait until it is gone: `AncsAdvertiser.release` for an incoming one, `gatt.disconnect()` before following a new address. The iPhone often links to the system before the app starts, so `reachOut` first asks `getConnectedDevices(GATT)` which remembered address is in use (`PairedIPhone.linkedToSystem`); without it the app waited about 65 s instead of 12 s. An existing link sends no new `ACL_CONNECTED`, so `LinkWatcher` must stay off in that case, or a stranger's broadcast is taken for the iPhone's.

46. **The `MessagingStyle` user must not be the sender**: passing the sender as "me" makes the watch show every received message as sent by the user (right side, no name). "Me" is a separate `Person` (`R.string.me`).

47. **A conversation title is glued to the sender's name** ("Group: Sender"), so it holds only real group names; the app name goes in `subText`. OnePlus watches show "null" without a title, so only they get the app name. A subtitle is a group name only for chat apps; in mail it is the subject, in calendars the place: those become the first line of the text.

48. **The notification list on Xiaomi Watch 5 may tint a small icon with another card's colour**: recycled cards keep the old tint, on and off. The colour we set is right. A coloured bitmap as small icon does not help: the system uses only its outline.

49. **`\b` treats Chinese characters as word characters on Android** (ICU), so `\bOTP\b` misses 「您的OTP為482913」, while JVM tests may pass. Use `(?<![a-z])`/`(?![a-z])`.

50. **Nothing public tells whether a link is encrypted**: `ACTION_ENCRYPTION_CHANGE` never arrives on Xiaomi Watch 5. A device that copies a remembered address could be taken for the iPhone (listed in `docs/KNOWN_ISSUES.md`).

51. **The main log buffer on Xiaomi Watch 5 can hold less than a minute** (Bluetooth and `lyra` messages flood it), while `events` lasts much longer. To time a notification, start `adb logcat` before sending it. The stack's own lines (`btif_gattc_on_notified_cb`, `length: 8` = an ANCS event) also appear with release builds, and `dumpsys notification` holds the iPhone's time (`when`) next to the posting time (`mCreationTimeMs`).

52. **No bitmap in a notification, whatever its size**: while Xiaomi Watch 5 dozes, `WearServices` hands notifications to the low-power chip (MCU), which vibrates and lists them. That channel refuses file descriptors, and `Icon.writeToParcel` turns every bitmap into shared memory (`asShared`), so one avatar made the whole hand-over fail: no vibration, and not listed until the watch woke up (`Failure to complete request #postLocalNotifications`, 1.0.5 to 1.0.9). `Avatar` therefore produces PNG data (`createWithData`), which travels inline below 16 KB; resource icons are fine too. The watch face can look lit while `mWakefulness=Dozing`. The chip's vibration never shows up in `dumpsys vibrator_manager`, so its absence proves nothing; nor do `notification_alert` with `buzz=0` and reason 256 (`MUTE_REASON_LISTENER_HINT`: SysUI alerts itself). Do not vibrate from the app: the listener hint blocks `USAGE_NOTIFICATION` for every app (`ignored_app_ops`), and it would double the chip's. Tell a new message from an update by the event ID, never by the notification ID.

53. **Never derive a watch notification ID from the ANCS UID**: iOS numbers notifications from the start again on every connection, so a new message replaced an unread one and a REMOVED cancelled the wrong one. `ShownNotifications.idFor` hands out IDs and forgets the UIDs on every connection. PendingIntent request codes and the group key use the same ID. It asks the system what is still listed: the app is not told about swipes or what survived a restart.

54. **`tryEmit` drops silently when the buffer is full**: on reconnect iOS sends the whole Notification Center in one burst, before the collector runs. The ANCS flows therefore have no limit.

55. **Remember a notification as seen only when nothing can stop it any more**: `RedeliveryFilter.remember` runs after the last suspension point. Remembering before the app name was read lost the message for good when the link dropped in between.

56. **A LOW channel and `FLAG_SILENT` do not keep our notifications quiet on Xiaomi Watch 5**: the status notification alerted on 10 of 18 posts. It now sets `FLAG_ONLY_ALERT_ONCE`, but whether that helps is unproven: other apps never alerted in the same record, with the flag (0 of 54) or without it (0 of 30).

57. **Every Intent that opens `MainActivity` must come from `MainActivity.openIntent()`**: with a different action or category than the launcher's, each tap on a notification stacked another screen. The activity is `singleTop`, not `singleTask`, which would close a permission dialog on top of it. An open app gets the tap in `onNewIntent`, not `onCreate`: it reconnects there only after the user's Disconnect, or for a notification while the service is not waiting (`AncsService.isPaused`), because every extra attempt counts towards gotcha 43.

58. **The new `writeCharacteristic(char, value, type)` and `writeDescriptor(desc, value)` throw when the Bluetooth process dies** (AOSP 14-16, a `RuntimeException`; the old overloads return false). Catch only that call: `CancellationException` is a `RuntimeException` too.

59. **An MTU report can arrive more than once per connection** (6 of 68 on Xiaomi Watch 5). Do not discover services again once ANCS is found: notifications that arrive during discovery are dropped.

60. **"Connected" does not mean notifications arrive**: Xiaomi Watch 5 stayed connected for 14 hours without one event (2027-01-02, cause unconfirmed). One known way: AOSP clears the local notification registration when the iPhone's services change (`bta_gattc_act.cc`), while the iPhone keeps sending. So Service Changed always leads to subscribing again on the same link (`Resubscription`), and the CCCD must be turned off first, or iOS does not list its Notification Center again.

61. **Silence alone proves nothing, and neither does a successful subscription**: `LinkCheck` asks first (`LinkProbe`: read the CCCD back, then Get App Attributes for an app that answered before). Busy, refused, timed out, any GATT error or nobody to ask means "unknown", never "failed"; only a CCCD that was really read as off counts. An "unknown" neither confirms nor clears an earlier failure, and the next check comes after the normal half hour. The recovery count goes back to zero only with a live event or a passed check, and once reading was broken only when a live message was read; resetting it on subscription, or because relisted messages can be read, would reconnect forever (gotcha 43). Relisted messages that can be read only take the notice down. Unreadable messages are counted by UID: one that keeps updating is still one. All timers and counts live in `LinkCheck`, never wake the watch, and use elapsed time except for stuck reading, which counts time awake.

62. **A write or read result may belong to the previous attempt**: characteristic UUIDs are the same in every round. `BluetoothGatt` takes one operation at a time (`mDeviceBusy`), so a result only counts after the stack has accepted ours; one that arrives while ours is refused and waiting to be tried again is an older one (`SubscriptionQueue`, `SubscriptionReader`).

63. **A number from before never identifies a call after the session changed**: iOS numbers everything again, so the old number may be another call or a message. All call screens and cards go away when the session ends, and come back from what iOS lists again. Every call Intent carries the session ID, the system's own call screen included, and every call has its own PendingIntents (`setIdentifier`), or the next call rewrites the buttons of the one on screen. To keep an answered call quiet, `HandledCalls` compares app, caller and Date after reading it, in memory only; when in doubt it rings, because a missed call is worse. Messages work the same way (`Relisted`), but there a doubt means leaving the card alone: removing the wrong one is worse than keeping it.

64. **The system silently drops a new notification once the app has 50**, counting queued and not-yet-cancelled ones. What we just posted is not in `activeNotifications` yet, so `ShownNotifications` counts it itself. The limit is 38, leaving room for the fixed notifications and for updates in progress.

65. **`delay` stands still while the watch sleeps** (it uses `uptimeMillis`): awake about 10% of the time, a 15-minute pause took 150 minutes. Long pauses therefore look at `elapsedRealtime` every 5 s (`SilentLinkPause.await`), and `LinkCheck` looks every 60 s. Short time limits still use `delay` and stretch to about 10 times; `docs/KNOWN_ISSUES.md` has a table. In tests use `ShadowSystemClock.simulateDeepSleep`; advancing the main looper hides this.
