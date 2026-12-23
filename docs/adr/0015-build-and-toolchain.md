# 15. Build output off the network share, and pinned versions

Status: accepted, 2026-12-23. Origin: chosen while building.
Partly changed by [ADR 26](0026-releases.md).

## Context

The owner's checkout lies on a network share, where Gradle cannot lock files. Other people's checkouts do not.

## Decision

The published `gradle.properties` is plain. The owner's copy has three more lines that move caches and build output to the local disk, and git ignores changes to it (`skip-worktree`). `mailfast.buildDir` is read in
`build.gradle.kts`.

The Compose BOM is pinned to 2026.09.00, since later ones need SDK 37.1. The release build is shrunk by R8 and signed with the debug key of the computer that builds it.

## Rejected

- Paths in the published file: they broke the build for everyone else.
- The same lines in `~/.gradle/gradle.properties`: they would affect every project.

## Consequences

To commit a change to `gradle.properties`, run `git update-index --no-skip-worktree gradle.properties` and leave out the three lines.

The debug key ties updates to one computer. An app built elsewhere cannot update this one without removing it first.

## Look at this again when

The app goes to anyone else. It needs a proper signing key first, and changing keys later means reinstalling.
