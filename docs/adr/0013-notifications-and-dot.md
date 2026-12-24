# 13. Notifications, and an unread dot carried by the standing notice

Status: accepted, 2026-12-23; hiding the notice added 2026-12-24. Origin: Both were asked for by the owner; the method was chosen while building.

## Context

Android shows a dot on an app's icon only on behalf of a notification. A new-mail notification goes away when it is dismissed, and the dot with it, though the mail is still unread. The background
service must show a notice anyway ([ADR 5](0005-background-delivery.md)).

## Decision

Unread mail that arrives while the app is not open raises a notification with Archive and Mark as read. It goes away when the message is read on any device.

The standing notice has two channels. With no unread mail it uses `connection`, which has no dot. With unread mail it uses `unread`, which has one, and says "5 unread messages". A setting turns the dot off.

Android turns the notice of a running service back on if the app hides it, and shows its icon in the status bar. Only the person can hide it. So the app offers this
once after setup, and a line in the settings leads to Android's switch.

While the notice is hidden, unread mail gets a notification of its own for the dot. The service then holds on to a different notification id (`HIDDEN_ID`), because Android ignores an
update that moves a visible notice to a hidden channel, and the old text would stay. Changing the id needs no stop of the service, which Android might not let start again.

## Rejected

- A second, silent notification for the dot: two notices where one will do.
- Changing the dot on one channel: Android fixes that when the channel is created.

## Consequences

The dot needs instant delivery. Swiping the notice away can remove the dot until the unread count changes. Pixels show a dot and never a number.

Channel ids are permanent. To change a channel's sound or dot for people who have the app, make a new id.

Android forgets that someone hid the notice if it has never been shown, so the service always starts with the plain one.

## Look at this again when

The app drops the foreground service. The dot then needs another carrier.
