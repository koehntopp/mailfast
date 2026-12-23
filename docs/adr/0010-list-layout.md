# 10. One list, no bottom menu, favourites on top

Status: accepted, 2026-12-23. Origin: asked for by the owner.
The look of the rows was changed by [ADR 24](0024-list-rows.md).

## Context

The first version copied the iPhone picture, with a bottom menu for folders, settings and unread. In use, the menu repeated what the folder dropdown did.

## Decision

The top bar holds Edit, the folder dropdown and a settings button. There is no bottom menu and no filter. A bottom bar appears only while messages are being selected.

The three lines of a row sit close together. "Favourites" means starred messages. They stand in their own group above the rest, with a setting that is on by default. Up to 100 per
folder are fetched, whatever their age, because a list of only recent stars would look complete and not be. Spam and Trash have no such group.

## Rejected

- Bottom menu and unread filter: built, then removed at the owner's request.
- Favourites as people instead of messages: a possible reading of the word, but Fastmail already syncs stars.

## Consequences

A starred message appears once, in the top group, not again by date. There is no conversation view; each message is its own row.

## Look at this again when

Someone asks for conversations. That changes the list, the cache and the notifications together.
