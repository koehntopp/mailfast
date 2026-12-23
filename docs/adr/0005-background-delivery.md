# 5. Hold a push connection open in a foreground service

Status: accepted, 2026-12-23. Origin: Background fetching "just like the Gmail app" was asked for by the owner; the method was chosen while building.

## Context

Gmail gets its mail through Google's push service. That service needs a server which receives Fastmail's events and passes them to
Google, and [ADR 3](0003-fastmail-only.md) rules out a server.

## Decision

`PushService` is a foreground service of type `specialUse`. While it runs, `Repo` keeps Fastmail's JMAP event stream open. An event only says
that something changed; the app then syncs. A dropped connection is tried again after 2 seconds, doubling up to 5 minutes.

`SyncWorker` syncs every 15 minutes, the shortest period Android allows, and restarts the service. The app asks once to be freed from battery limits.
"Instant delivery" in the settings turns the service off and leaves the 15-minute check.

## Rejected

- Google's push service with a relay server: best for the battery, but someone must run the relay and trust it.
- Periodic checks alone: mail up to 15 minutes late, and later still when the phone sleeps.
- Service type `dataSync`: Android 15 and later limit it to a few hours a day.

## Consequences

Mail arrived within seconds in the emulator, also in forced deep sleep once the battery limits were lifted. Android demands a standing notice
([ADR 13](0013-notifications-and-dot.md)).

Nobody has measured the battery cost. Google Play reviews `specialUse` services and battery exemptions by hand, so a Play release may be refused.

## Look at this again when

The battery cost turns out to be high, or the app is to be sold through Google Play.
