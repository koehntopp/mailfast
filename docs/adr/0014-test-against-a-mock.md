# 14. Test the real sync code against a small mock server

Status: accepted, 2026-12-23. Origin: chosen while building.

## Context

The hard bugs are in the order of events between phone and server. Tests must not need a Fastmail account or send real mail.

## Decision

`tools/mock_jmap.py` is a JMAP and OAuth server in one Python file with no dependencies. The tests in `SyncTest.kt` run the real client, cache and engine against it.
Its `/ctl/` paths deliver mail, change it as another device would, and end sign-ins. A debug build can use the same server; a release build cannot.

Screens are checked by hand in the emulator. Android 17 blocks local network addresses, so the emulator reaches the server through `adb reverse`.

## Rejected

- Mocking the client class: would skip the JSON, HTTP and error handling, where bugs live.
- A real JMAP server such as Cyrus or Stalwart: closer to the truth, but slow to set up and it lacks Fastmail's OAuth.

## Consequences

The 32 tests take about 5 seconds. The mock says what we believe Fastmail says, so it cannot catch a wrong belief. New server behaviour goes into the mock first.

There are no automated tests of the screens and no continuous integration.

## Look at this again when

The screens break without anyone noticing, or outside contributions arrive.
