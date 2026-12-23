# 13. Notifications, and an unread dot carried by the standing notice

Status: accepted, 2026-12-23. Origin: Both were asked for by the owner; the method was chosen while building.

## Context

Android shows a dot on an app's icon only on behalf of a notification. A new-mail notification goes away when it is dismissed, and the dot with it, though the mail is still unread. The background
service must show a notice anyway ([ADR 5](0005-background-delivery.md)).

## Decision

Unread mail that arrives while the app is not open raises a notification with Archive and Mark as read. It goes away when the message is read on any device.

The standing notice has two channels. With no unread mail it uses `connection`, which has no dot. With unread mail it uses `unread`, which has one, and says "5 unread messages". A setting turns the dot off.

## Rejected

- A second, silent notification for the dot: two notices where one will do.
- Changing the dot on one channel: Android fixes that when the channel is created.

## Consequences

The dot needs instant delivery. Swiping the notice away can remove the dot until the unread count changes. Pixels show a dot and never a number.

Channel ids are permanent. To change a channel's sound or dot for people who have the app, make a new id.

## Look at this again when

The app drops the foreground service. The dot then needs another carrier.
