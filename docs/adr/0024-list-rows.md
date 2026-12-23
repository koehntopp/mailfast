# 24. Rows with a coloured bar and a small sender picture

Status: accepted, 2026-12-23. Origin: the owner sent a picture of the design. Changes how rows look in [ADR 10](0010-list-layout.md); the rest of that record stands.

## Context

Rows had a large round picture on the left, which took width from all three lines, and a rule between them.

## Decision

A bar in the sender's colour runs down the left of each row. A small picture stands beside the name, and the subject and preview start below it. There are no rules
and no arrows. A chosen row gets a rounded grey ground.

The colour is worked out from the address, so a sender keeps it. Initials use the same colour on a pale ground, everywhere in the app.

The picture did not show unread mail, stars or attachments. An unread message has a blue dot before the time, and its sender, subject and time are strong. On a read message all three are plain and grey. (Until 1.14 the sender was bold on every row, and the owner found the two hard to tell apart.) The bar and the picture stay as they are, because they show who wrote. The star and paper clip stay on the right.

## Rejected

- The mail service icons in the picture: the owner did not want them, and there is only one account.
- Bold type without the dot, as in a second picture: easy to miss on a single row or in large type.
- Bold subjects on every row, as in the picture: read and unread mail would look too much alike.

## Consequences

There are eight colours, so different senders can share one. The colour helps the eye; it does not identify anyone.

## Look at this again when

The app handles several accounts, because the bar could then show the account.
