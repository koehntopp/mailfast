# 2. Native Android with Kotlin and Compose, and few libraries

Status: accepted, 2026-12-23. Origin: Android was asked for by the owner; the tools were chosen while building.

## Context

The first draft was an iOS app, because the design came as an iPhone picture. The owner wanted Android. The app must start fast and work
in the background, which is where Android is strictest.

## Decision

Kotlin and Jetpack Compose with Material 3, one module, no dependency injection framework. `Repo` is the one long-lived object and
`App` creates it. JSON goes through Android's own `org.json`, storage through Android's own SQLite classes, HTTP through OkHttp.
Android 10 (API 29) is the oldest version supported.

## Rejected

- Flutter or React Native: another layer between the app and the background rules it depends on.
- Room, Hilt, Retrofit, a JSON library: each saves a few lines here and adds build steps and updates.
- A JMAP library: the app uses a handful of JMAP methods, and `JmapClient.kt` covers them.

## Consequences

The app file is about 3.3 MB. SQL and JSON mapping are written by hand in `core/Store.kt` and `core/Models.kt`, so the compiler does
not check them; the tests do.

## Look at this again when

The database needs more than a few simple tables, or a second module appears.
