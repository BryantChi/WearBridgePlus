# Future Work

## App Icon Support
- Currently 24dp white Material Design vector drawables with 25% padding
- Upgrade to Play Store PNGs as `largeIcon` for full-color icons

## Multi-Device Pairing
- Support pairing with multiple Wear OS watches
- Persist bonded device list and per-watch notification category preferences
- Only one watch active at a time (BLE limitation with ANCS)

## Health Data Bridge
- Recording on the watch is done (`health/`, see `docs/HEALTH_SERVICES.md`); the transfer to iPhone is not
- Requires a versioned custom BLE service on both sides + HealthKit entitlement (`docs/HEALTHKIT_INTEGRATION.md`)
- Sleep stages, SpO2, HRV and stress are not in the public watch API: never estimate them

## Quick Reply List Sync
- The iOS app's editable reply list stays on the iPhone; the watch uses its built-in `R.array.quick_replies`
- Sync it over a companion characteristic (read on connect, notify on change)

## iOS Shortcut Template
- Provide a pre-built "WearBridge Reply" shortcut for download
- Currently users must create the iOS Shortcut manually to handle quick reply text
