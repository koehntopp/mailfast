# 7. Apply changes at once and queue them for the server

Status: accepted, 2026-12-23. Origin: chosen while building.

## Context

Archiving in a train tunnel should work, and should not wait for an answer when there is one.

## Decision

Each change (`MailOp`) is applied to the cache and written to an `ops` table in one step. A sync sends the queue first, in order. Fresh server data gets the
waiting changes applied on top before it is stored. If Fastmail refuses a change, the app fetches the real state of that message.

Sending mail is the exception. It is never queued and never repeated on its own.

## Rejected

- Waiting for the server: slow, and fails offline.
- An outbox for sending: a lost answer could send the same mail twice. When the outcome is unclear, the app says so and points to the Sent folder.

## Consequences

Changes survive a restart. Writing mail offline is possible, since the draft is kept on the phone, but sending needs a connection.

## Look at this again when

People ask for sending offline. That needs a way to tell whether the first try went through.
