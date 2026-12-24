# 29. Conversations share a row and a page

Status: accepted, 2026-12-24. Origin: asked for by the owner; the details were chosen while building.
Replaces the sentence in [ADR 10](0010-list-layout.md) that each message is its own row.

## Decision

Fastmail says which messages belong together, with a `threadId`. The app does not guess from subjects.

In the list, a conversation is one row. It stands where its newest message in this folder would stand, shows who wrote, and counts the whole
conversation, with your own replies. It is bold while any message in it is unread.

On its page, the oldest message is at the top. The newest one is open, and so are those that were unread and those a search found. The others take one line
each; a tap opens them. If a long row of old messages would hide the first open one, the page starts there.

An action on a row or in the top bar covers the messages that are in the folder on screen. So archiving a conversation leaves your replies in Sent. It
includes messages too old for the loaded part of the list, or they would bring the row back. Two actions touch one message only: marking as unread and
adding a star go to the newest one in this folder, not to your reply in Sent.

A conversation is a favourite if any message in it has a star, in whatever folder. Removing the star removes all of them.
So the app asks Fastmail once per folder for conversations with a star anywhere in them, up to 100, and fetches a conversation when one of its messages gets a star,
even if the phone has never seen that message. Labels go to every message on the page. Each open message has a menu for itself.

Messages in Trash, Spam and Drafts show only when that folder is open.

A setting turns all this off. Then each message has its own row and page, as before.

## How the cache keeps up

The first time a conversation is needed, the app asks for all its messages and notes that it is whole. After that the normal sync keeps it whole,
because it hears of every new message in the account. The app does this ahead for the 50 newest inbox messages.

## Rejected

- Letting the server fold conversations in its answers: the list is built from the cache, and the cache needs the single messages.
- All messages of a conversation in one web view: one sender's styles could then change how another's mail looks.
- One notification per conversation: "Archive" and "Mark as read" on a notification are about the message it shows.

## Consequences

Updating to this version fetches the list once more. The unread dot and Fastmail's folder counts still count messages, not conversations.
Up to 200 messages of a conversation are fetched.

## Look at this again when

Someone misses quoted text being folded, or wants a conversation to move up when they reply to it.
