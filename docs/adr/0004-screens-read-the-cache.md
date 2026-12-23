# 4. Screens read only from the cache on the phone

Status: accepted, 2026-12-23. Origin: the goal was asked for by the owner; the design was chosen while building.

## Context

The main demand: whenever the app opens, it has the latest state and does not visibly start loading.

## Decision

`core/Store.kt`, an SQLite database, is the only source for the list. `core/SyncEngine.kt` writes to it. `Repo.version` goes up on
each change, and the screens read again. The first 30 messages are read before the first frame is drawn. The 50 newest inbox messages are stored with
their contents.

Bodies are cut into pieces of 200,000 characters, because Android cannot read a database row above about 2 MB.

## Rejected

- Loading from the network and caching the answer: shows a spinner or old data, and then jumps.
- Keeping every message on the phone: slow first sync and much space, for mail few people open again.

## Consequences

The app opens offline. Older mail and other folders do load on first opening, 50 messages at a time. Search shows cached hits first,
then the server's.

Reading the first rows on the main thread is deliberate. It must stay small.

## Look at this again when

Opening takes noticeably long, or people want whole folders offline.
