# BLE & ANCS Protocol Details

## ANCS Characteristics

| Characteristic | UUID | Role |
|---|---|---|
| Notification Source | `9FBF120D-6301-42D9-8C58-25E699A21DBD` | Subscribe — 8-byte event notifications |
| Control Point | `69D1D8F3-45E1-49A8-9821-9BBDFDAAD9D9` | Write — request attributes / perform actions |
| Data Source | `22EAC6E9-24D6-4BB5-BE44-B36ACE7C7BFB` | Subscribe — fragmented attribute responses |

**Subscribe to Data Source BEFORE Notification Source** (Apple requirement).

## BLE Connection Flow

1. Watch scans → finds iPhone (or uses bonded device)
2. `connectGatt()` → `onConnectionStateChange(CONNECTED)`
3. `requestMtu(512)` → `onMtuChanged` → `discoverServices()`
4. Not bonded (whether or not ANCS is visible) → `createBond()` on a device marked `ADDRESS_TYPE_RANDOM` (otherwise it pairs over BR/EDR) → iOS pairing dialog; gives up after 60 s. The bond may finish under another address (gotcha 38): that device becomes the target and is saved, while the existing link is used to subscribe
5. `BOND_BONDED` → `discoverServices()` again → ANCS visible
6. Subscribe DS CCCD → Subscribe NS CCCD → session active (guard against double subscription)
7. NS events → fetch attributes via CP → parse DS → post Android notification
8. Service Changed while subscribed → `Resubscription` on the same link: wait (1, 2, 5, 10, 30, 60 s; 60 s without a change starts over), discover, turn the NS CCCD off, subscribe DS and NS again. The user sees a change only after 30 s. Three rounds without any answer drop the link; an iPhone that answers without ANCS keeps it and is looked at every 10 min
9. Every successful subscription is a new session (`BleConnectionManager.session`), reconnected or not: UIDs, buttons, queued events and calls of the old one are void

## Keeping Track of Whether Notifications Arrive

`LinkCheck` decides, `LinkKeeper` acts, once a minute while the watch is awake anyway (from 60 s after subscribing):

| When | What |
|---|---|
| 30 min without any NS event (5 min when the app is opened) | Check: read the NS CCCD back, then ask for the name of up to 3 apps that answered before (kept across connections) |
| CCCD was on before and is now read as off, or 2 apps do not answer | Failed; check again after 2 min |
| Anything else (CCCD error or timeout and an app answers, nobody to ask, busy) | Unknown: no failure, but it does not clear one either; next check after 30 min |
| 2 failures, nothing good in between, the last check failed | Recover: subscribe again on the same link → reconnect → reconnect 30 min later → stop and show `not_receiving`. Counted across connections. After the 30 min it checks once more first: passed means it is over, unknown means asking again every 30 min |
| Live NS event (not pre-existing, over 60 s after subscribing) or a passed check | Counts start over |
| 3 h without a live event, whatever the checks say | Subscribe again; next after 6 h, then never until a live event. Comes before a check that is due: a watch that wakes only briefly has time for one thing |
| Reading: nothing finished for 5 min awake, or given up, with at least 2 different UIDs | Recover, as above; only reading a live one starts the count over |
| `not_receiving` is shown | Taken down by a live event or a passed check; if it was shown because of reading, by any message that can be read, relisted ones included, without starting the count over |

Nothing is done while a call rings or is in progress (2 h at most) or while messages are being read.

## Reconnection

- `autoConnect=true` in `connectGatt()` for bonded devices (chipset whitelist, battery efficient)
- **`ReconnectMode`** (SharedPreferences `wearbridge`/`reconnect_mode`) is set by the pairing path: companion-app pairing → `AUTO_CONNECT` (default, everything below); **Pair Without App** → `ADVERTISE`
- `ADVERTISE` mode (`IPhoneWaiter`), while Disconnected/Error, never before the first pairing (`expectsIPhone`):
  - **Advertise** ANCS service solicitation (`AncsAdvertiser`, name in the scan response), restarted every 60 s; no answer from the stack within 5 s counts as a failure. The iPhone links into the GATT server by itself and gets `attach()` when its address is the saved one or is bonded. Any other address is never accepted: that link is released and the saved address is tried instead (`claim`, at most every 1 → 15 min), and only within 2 min after the user tapped Reconnect is the incoming address paired again
  - **Reach out** to the saved address as a backup, 15 s per attempt, after 10 s, 40 s, 160 s, then every 15 min. Xiaomi Watch 5 stops after 3 attempts per absence and 5 `claim`s (gotcha 43); other watches never stop and leave `autoConnect` running in between. Counts and pauses are reset only after 60 s of stable connection or when Bluetooth comes back on; Reconnect only shortens the pause. Quiet attempts (`quietGatt`) do not change the connection state until the link is up, and never cut in while a dropped link is being retried (`isGettingThrough`)
  - Service start and Reconnect also make one visible 15 s attempt (`reachOut(quietly = false)`)
  - `scheduleReconnect()` and `onBluetoothOn()` do nothing in this mode. Paused while the pairing screen advertises (one shared `AncsAdvertiser`, one GATT server). Removing the bond on the watch forgets the saved address. User Disconnect stops everything (`isUserDisconnected`) until the app reopens or Reconnect is tapped
- **Xiaomi Watch 5** (`isXiaomiWatch5`, gotchas 35, 40, 41, 45): random addresses are marked as random; the saved address stays valid while any BLE bond exists that is not a headset or keyboard; when the stack renames the iPhone, `LinkWatcher` finds the new address and the last two are remembered; when the iPhone is already linked to the system, the address in use is taken from there (`linkedToSystem`); after a pairing the stack reports as failed, the app keeps waiting for the iPhone when the system does hold a BLE bond. The first pairing is the same as on other watches: iPhone Settings → Bluetooth → Other Devices, once
- **Linked but the iPhone never answers the subscription** (`SilentLinkPause`, both modes): given up after 20 s; the first two retries are immediate, then 1, 2, 4, 8, 15 min. Only a live event or a passed check resets the count. It applies right after such a failure only, never to an ordinary disconnection; Reconnect and Bluetooth turned on skip the wait
- `AUTO_CONNECT` backoff: 3s → 6s → 12s → 24s → 30s cap; resets once ANCS is subscribed, not on link-up
- Bonded but no ANCS service: a known iPhone keeps the link and waits for `onServiceChanged`, then drops it and retries with the backoff (never gives up); an unknown device gets 2 quick retries, then an error
- `START_STICKY` service + `BootReceiver` for persistence
- `PairedIPhone.find()` prefers the saved address, then matches device names containing "iPhone", "AncsBrid", "AncsBridge", "WearBrid", "WearBridge"
- GAP Device Name characteristic (0x2A00) read after ANCS connects for real iPhone name
- GATT callbacks run on the main thread (`connectGatt` with a main-looper `Handler`), like the coroutines sharing the connection state
- Bluetooth turned back on → immediate reconnect (`ACTION_STATE_CHANGED`); a failed service discovery or ANCS CCCD write drops the link so the normal reconnect starts over; bond events for other devices are ignored
- A link lost while a call rings dismisses the call screen (its REMOVED never comes)

## Silent/Pre-existing Notification Handling

- iOS replays everything in its Notification Center on every connection, with new UIDs. `MissedMessages` finds the ones that came while disconnected: dated after the newest message handled before (iPhone time on both sides; only that time is stored, never content). They go to the `quiet` channel and never ring. Pre-existing incoming calls ring only after subscribing again on the same link, unless `HandledCalls` recognises one that was answered or declined (by app, caller and Date, so the content is read first; unreadable ones ring); calls in progress are always listed quietly. Everything else on the very first connection is skipped without reading
- **Messages that came while subscribing again alert** although iOS flags them as old: gap of 2 min at most, dated no earlier than 2 min before it began, not handled before (`AncsSession.isFromGap`). However long the gap (the watch may have slept halfway), those dated less than 2 min before the relisting event arrived alert too. Alert or quiet is decided in `AncsService.deliveryOf` only
- Missed messages are held in memory (`MissedBatch`) until everything is read or 60 s have passed, then only the ones that fit are posted, oldest first, yielding after each so a call is not held up. Flush them before the session changes
- That time is saved only when nothing is left to read (queue, retries) and the session is 60 s old, otherwise a drop in between loses messages. The start of the search is fixed when the session starts
- `ReadingQueue` reads new notifications before old ones. A read without an answer is tried 3 times, 1 s apart, without blocking the queue; calls are not retried (they would ring again)
- Relisted notifications are matched with the cards already on the watch by content (`Relisted`, in memory): clearing one on the iPhone then removes the card, an update replaces it, and the number on the unlisted card goes down. Only when everything relisted was read and exactly one on each side has that content, otherwise nothing is touched. The watch's side (unlisted ones included) is counted when the numbers change and stays ambiguous for the whole session: after one of two is swiped away or pushed out, the other may be the one the iPhone no longer has
- `ShownNotifications` keeps 38: ones that alerted rank by arrival, the rest by the iPhone's date, never by posting order; calls in progress are never pushed out. Missed ones that do not fit are counted on one quiet card (`UnlistedNotice`, ID 994), which goes down when they are cleared on the iPhone. It hands out the watch notification IDs (gotcha 53), and posts them through `MessageGroup` (gotcha 13)
- Messages dated before the connection but not flagged as old alert once per connection; the rest go to `quiet` (`AncsSession.isAnotherFromBefore`)
- Backlog that iOS re-sends without the flag is recognised by its Date attribute (`AncsSession.isBacklog`: first 60 s, dated more than 2 min before the session). It is fetched but not shown. The old rule — drop every non-call event for 60 s — lost real messages
- One Control Point request at a time (`AncsRequester`, 5 s timeout); responses for another UID are discarded
- Events that are removed, or whose session ended, while being read are dropped (`QueuedEvent.isRemoved`, `isStale`)
- Message length is requested as 1024 bytes; at the limit the text is cut on a UTF-8 boundary and ends with "…"
- **Never use `setNotificationSilent()`** — it kills heads-up overlays on Wear OS (sole exception: the call-in-progress ongoing notification)

## Notification Channels

Channels are **versioned** (suffix `_v7` etc.) because Android permanently caches channel settings. Bump version in `AncsApplication.kt` to change settings.

Current channels: `service`, `media`, `quiet` (LOW), `incoming_call`, `messages`, `email`, `social`, `schedule`, `other` (`IMPORTANCE_HIGH`, system-default sound). `quiet` is for apps set to Quiet and for quiet hours — a LOW channel, not `setNotificationSilent()`. Vibration comes from the channels: a non-default vibration style uses its own channel set (`alertChannelId(base, vibration)`). While Xiaomi Watch 5 dozes, its low-power chip vibrates (gotcha 52).

## Telecom Framework (Incoming Calls)

1. `AncsConnectionService` registers a `PhoneAccount` with `CAPABILITY_SELF_MANAGED`
2. On cat=1 NS event, `TelecomManager.addNewIncomingCall()` is called immediately
3. System creates `AncsCallConnection` via `onCreateIncomingConnection()`
4. Caller name updated when attributes arrive (~1s later)
5. Answer/Decline sends ANCS action back to iPhone
6. Fallback: CallStyle notification + direct `startActivity()` if Telecom rejects

## Call State Dismissal (Three Layers)

When a call is answered on the iPhone, the watch overlay transitions from "Incoming Call" to "Active on iPhone" (auto-dismisses in 5s). Three detection layers:

1. **Companion BLE** (opt-in): `CXCallObserver` → call state characteristic `A0E3D5B4-...` → watch subscribes for notifications. Toggle: Settings → Live Call Status. The state is derived from all incoming calls (a waiting call that rings wins over the active one; outgoing calls are ignored); "ended" turns into idle 2 s later.
2. **ANCS MODIFIED**: NS event with EventID=1 for active call UID triggers overlay transition.
3. **Safety timeout**: 45-second auto-dismiss if no events arrive.

## Companion Service Characteristics

All three require an encrypted (bonded) link: `readEncryptionRequired`, `writeEncryptionRequired`, `notifyEncryptionRequired`. A restored service without them is discarded.

| Characteristic | UUID | Role |
|---|---|---|
| Connection Status | `A0E3D5B2-4C6F-4E8A-9B2D-7F1E3A5C8D0B` | Read/Notify — watch reads to signal connection |
| Quick Reply | `A0E3D5B3-4C6F-4E8A-9B2D-7F1E3A5C8D0B` | Write — watch sends `"callerName\|replyText"` |
| Call State | `A0E3D5B4-4C6F-4E8A-9B2D-7F1E3A5C8D0B` | Read/Notify — iPhone pushes call state (0x00=idle, 0x01=ringing, 0x02=active, 0x03=ended) |

## Quick Reply Flow

1. Watch: user taps quick reply → ANCS negative action + BLE write to quick reply characteristic (retried while the first write is in flight; a failure shows a toast)
2. iPhone: `PeripheralManager` receives write → `QuickReplyLauncher` opens `shortcuts://run-shortcut?name=WearBridge%20Reply&input=text&text=…` (`&`, `=`, `+` percent-encoded)
3. iOS only opens URLs from the foreground: with the app in the background (the usual case), the reply becomes a local notification and tapping it runs the shortcut
4. User creates iOS Shortcut "WearBridge Reply" to send SMS/iMessage with the input text
5. The reply list edited in the iOS app is not synced: the watch offers its built-in list (`R.array.quick_replies`)

## iPhone Companion App Watch Detection

The iPhone can't detect ANCS connections (system-level). Instead, `CBCentralManager.retrieveConnectedPeripherals(withServices:)` probes for devices with standard BLE services (Device Info 0x180A, Battery 0x180F, etc.) and filters by known watch name patterns. Polls every 10 seconds.

## App Icon Mapping

ANCS never sends icons, so they are bundled: `AppIconTable.kt` maps icon + color + optional multicolor logo (`drawable-nodpi/logo_*.png`) to iOS bundle IDs. Verify every new bundle ID with `itunes.apple.com/lookup?bundleId=` first: a wrong one fails silently. Unknown apps use the ANCS category icon, then the first character of the app name. App names come from the iPhone (`GetAppAttributes`, cached per process) with the built-in list as fallback.

Small icons are white 24dp vectors (viewport 32, translate 4) that the system tints, so color goes into the avatar (`Avatar.kt`, PNG data and never a bitmap, gotcha 52): always the app icon, so an opened message looks like its card in the list (sender initials were tried in 1.0.5-1.0.10 and confused the user). It is set both as the `Person` icon and as `largeIcon`. SVG arc flags must be separated when converting (`a1 1 0 0 1 …`), or Android cannot parse the path. Icons with their own licence terms are left out (`THIRD_PARTY_NOTICES.md`). `AppIconMapperTest` and `AvatarTest` save overview PNGs to `app/build/reports/screens/`.

Text is tidied in `planNotification` **after** codes are masked, never before. Title, subtitle and text are clues for each other: the word "code" may be in one and the digits in another. The subtitle is the group name for chats, otherwise the first line of the text (gotcha 47). Call screen uses 3 Lucide stroke icons. Watch UI uses Material Icons Extended.
