# 21. Labels are set from the message, one at a time

Status: accepted, 2026-12-23. Origin: the labels button and the lasting "Reply all" were asked for by the owner; the details were chosen while building.

## Context

To Fastmail, folders and labels are the same thing, and a message can be in several. Until 1.8 the app could only move a message from one to another.

## Decision

A button at the top of an open message shows all labels with a box to tick. Each tick is one change (`MailOp.Label`) in the queue of [ADR 7](0007-queue-of-changes.md). It
touches that label alone, so labels set elsewhere in the meantime stay.

Folders with a job of their own, such as Inbox, Archive and Trash, are not in the list. "Archive", "Delete" and "Move to" deal with those.

Fastmail refuses mail that is nowhere. A message that loses its last label goes to the archive.

"Reply all" is always there. With one recipient it does the same as "Reply".

## Rejected

- Hiding "Reply all" when there is one recipient: that is how it was. The button came and went, and the others moved with it.

## Consequences

Labels cannot be created in the app, or set for several messages at once. Accounts that use folders see the same list, and a ticked folder holds the message in addition to its old one.

## Look at this again when

Someone wants to label many messages at once.
