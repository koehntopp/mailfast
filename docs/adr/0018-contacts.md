# 18. Find recipients in Fastmail's contacts, kept on the phone

Status: accepted, 2026-12-23. Origin: the lookup was asked for by the owner; the source and method were chosen while building.

## Context

Until 1.5 the compose window suggested only people from recent mail. Fastmail keeps contacts and offers them over JMAP
([RFC 9610](https://www.rfc-editor.org/rfc/rfc9610)), with a scope of their own.

## Decision

The app copies names, nicknames, companies and addresses into its own database and looks there while the user types, as
[ADR 4](0004-screens-read-the-cache.md) demands. It asks for changes with every sync, at most every 15 minutes, and when the compose window opens. If
anything changed, it fetches all contacts again.

`core/People.kt` matches the beginnings of words, in any order, and ignores accents. Contacts with recent mail come first, then other contacts, then
people known only from mail.

New sign-ins ask for mail and contacts. Older ones go on working for mail, and the compose window and the settings offer to sign in again.

## Rejected

- The phone's address book: needs an Android permission, and holds Fastmail's contacts only if something syncs them there.
- Asking Fastmail at each keystroke: slow, and useless offline.
- Fetching only changed contacts: more code for a list that rarely changes.

## Consequences

Fastmail has no read-only scope for contacts, so the key could change them. The app never does; keep it so, or write a new record.

Suggestions show only pictures that are already stored. Otherwise looking someone up would tell Gravatar about them
([ADR 11](0011-gravatar.md)).

Contact groups cannot be used as recipients. New correspondents are not saved as contacts.

## Look at this again when

Someone has so many contacts that fetching them all is slow, or wants to edit contacts in the app.
