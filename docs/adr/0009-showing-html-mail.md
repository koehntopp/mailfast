# 9. Show HTML mail in a locked-down web view

Status: accepted, 2026-12-23. Origin: chosen while building.

## Context

A mail can contain any HTML its sender likes. Remote images tell the sender when and where it was opened.

## Decision

The message is shown in a `WebView` with scripts, file access and content access off, and a content policy that allows only inline styles and
embedded images. Remote images load only if the user taps for them or allows them in the settings. Links open in another app, after a real tap, and only for `http`, `https`, `mailto`
and `tel`.

The sender's real address is always visible under the name, since a name can claim anything. HTML mail is shown on white, in dark mode too.

The web view is never much taller than the screen. It sits in a frame with the full height of the message and moves along as the page is scrolled (`Window` in `ReaderScreen.kt`).
At first it was as tall as the message. After zooming, the first lines could then no longer be reached, the end had a gap below it, and Android warned that it lacked the memory to draw it.

## Rejected

- Cleaning the HTML with our own filter: easy to get wrong. The filter that hides remote images is only for looks; the policy and `blockNetworkLoads` do the blocking.
- Recolouring mail for dark mode: breaks many layouts.

## Consequences

Some mail looks plain until images are allowed. Replies and forwards quote plain text only, so formatting is lost.

## Look at this again when

White mail at night becomes a complaint, or people need to write formatted mail.
