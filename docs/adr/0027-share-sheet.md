# 27. Take what other apps share

Status: accepted, 2026-12-23. Origin: asked for by the owner; the details were chosen while building.

## Decision

MailFast takes text and files of any kind from the share sheet and opens a new message with them. Nothing is sent until the person taps "Send".

If a message is already being written, the app asks whether to add the share to it or to discard it and start again. It never throws a draft away unasked.

Any app can send a share, so `Share.kt` trusts nothing in it. It takes only `content://` addresses, and none that belong to MailFast. Otherwise another app could make it attach
its own private files. An old share that Android repeats from the list of recent apps is ignored.

Uploads run in the view model, not the compose screen, so turning the phone does not stop them. Closing the message does.

## Rejected

- Keeping a share until after signing in: rare, and the permission to read the files may have run out by then.
- People from recent mail as targets in the share sheet: more work, and it shows names on the system's screen.

## Consequences

MailFast is offered for every kind of file, even those too large to mail. Fastmail then refuses the upload and the app says so.

## Look at this again when

Someone wants to share straight to a person.
