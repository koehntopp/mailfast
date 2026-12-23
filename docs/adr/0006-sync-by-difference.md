# 6. Sync only what changed, and know where the cache has gaps

Status: accepted, 2026-12-23. Origin: chosen while building.

## Context

Syncs run often, so an idle one must be cheap. Folders are loaded in pages, so the cache is never the whole truth.

## Decision

A sync sends one request: the folder list, `Email/changes` since the last state, and the changed messages. If Fastmail no longer knows the old state, the
app fetches the list afresh and replaces it in one transaction.

Each folder has a floor: the date down to which it is complete. The list stops at the floor, because an older message that was moved in would otherwise hide
the gap above it. One lock guards every step that reads server state and writes it, so an old answer cannot overwrite a newer one.

## Rejected

- Fetching the newest 50 each time: more data, and it misses changes further down.
- Showing whatever is cached: leaves holes in the list that look like lost mail.

## Consequences

When the stored form of a message gains a field, raise the database version and delete `emailState`, as version 2 did in `Store.onUpgrade`.
The next sync then fetches everything, and the old list stays until it has.

After a full refresh, unread mail newer than all cached mail counts as new, so its notification is not lost. This was a bug until 1.4.

## Look at this again when

Full refreshes become frequent.
