# 26. GitHub builds, signs and publishes releases

Status: accepted, 2026-12-23. Origin: the owner asked for releases built on GitHub, and chose the key and the version number.
Changes [ADR 15](0015-build-and-toolchain.md) on signing and [ADR 16](0016-publishing.md) on app files.

## Context

Android installs an update only if it has the same key as the app it replaces. Until now each computer signed with its own debug key.

## Decision

A tag such as `v1.14` starts `.github/workflows/release.yml`. It checks that the tag matches the version, runs the tests, builds, signs, checks the signature
and publishes the APK with the notes from `docs/releases`. The owner wants every release to list its changes there. The first release is 1.14; the numbers go on from the private versions.

Releases have a key of their own. GitHub keeps it as a secret, and the owner keeps the original outside the repository. Its SHA-256 begins `192aab96`. Local builds still use the debug key.

The actions are named by commit, because the job holds the key.

## Rejected

- The debug key for releases: it would have spared the owner one reinstall, but every project on that computer shares it and its password is known.
- Starting at 1.0: the records already speak of earlier versions.
- Building on the owner's computer: nobody else could see what went into the app.

## Consequences

If the key is lost, no update can replace an installed app, and everyone must reinstall. If it leaks, someone else can sign a false update. Anyone who can push a tag can publish.

A local release build cannot replace the published app on a phone.

## Look at this again when

The app goes to the Play Store or F-Droid, which have their own rules for keys.
