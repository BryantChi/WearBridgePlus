# Future Work

## Multi-Device Pairing
- Support pairing with multiple Wear OS watches
- Persist bonded device list and per-watch notification category preferences
- Only one watch active at a time (BLE limitation with ANCS)

## Health Data Bridge
- Recording on the watch is done (`health/`, see `docs/HEALTH_SERVICES.md`)
- Sending background heart rate to Apple Health is written and passes the automated tests, but is not verified on hardware and not released (`health/sync/`, `docs/HEALTHKIT_INTEGRATION.md`). Do not release it before H1 in `docs/TEST_PLAN.md` passes
- Everything else (steps, sleep, workouts, routes) is not transferred yet
- Sleep stages, SpO2, HRV and stress are not in the public watch API: never estimate them

## Quick Reply List Sync
- The iOS app's editable reply list stays on the iPhone; the watch uses its built-in `R.array.quick_replies`
- Sync it over a companion characteristic (read on connect, notify on change)

## iOS Shortcut Template
- Provide a pre-built "WearBridge Reply" shortcut for download
- Currently users must create the iOS Shortcut manually to handle quick reply text
