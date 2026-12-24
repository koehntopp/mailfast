# 28. Swipe between messages

Status: accepted, 2026-12-24. Origin: asked for by the owner; the details were chosen while building.

## Decision

In an open message, swiping left shows the next one in the list and swiping right the previous one. The bars stay where they are and act on the message on screen.

The order is the one the list had when the message was opened, kept in `Reading`. New mail does not move the page being read. Older mail is added at the end as it
loads. From a search, the swipe follows the results.

The messages on either side are prepared ahead, but they do three things only once they are on screen:

- They are marked as read, when the page has come to rest.
- They load remote images, because those tell the sender that the message was opened.
- They are drawn. Android 17 crashes in its own drawing code when a web view outside the screen is faded out.

A zoomed message keeps the finger to itself. To turn the page, zoom out or swipe on the header.

## Rejected

- Following the live list: the page would change under the reader when mail arrives or a star moves it.
- Turning the page at the edge of a zoomed message: too easy to do by accident.

## Consequences

Up to three web views are in memory at once. A web view also asks to be scrolled into view while it zooms, and the pager took that as a wish to turn the page. `Upright`
in `ReaderScreen.kt` passes on only the vertical part.

## Look at this again when

Archiving should go on to the next message instead of back to the list.
