# 25. Labels stand at the end of the preview line

Status: accepted, 2026-12-23. Origin: asked for by the owner, who chose this from three drawings.

## Context

[ADR 21](0021-labels.md) let the app set labels, but the list did not show them.

## Decision

Up to two labels stand as small coloured chips at the right of the preview, then "+1" for the rest. Long names are cut. Every row keeps its height.

Inbox, Archive and other folders with a job of their own are never shown. Inside a label, its own chip is left out, because every message there has it. Search results show all.

The app works out the colour from the label's id and uses it in the labels menu too.

## Rejected

- Coloured dots beside the time: the reader would have to learn the colours, and unread mail has a dot there already.
- A fourth line for the labels: rows would differ in height and fewer would fit.
- Fastmail's own label colours: the JMAP standard has no field for them, and one search found no word that Fastmail offers them to other apps.

## Consequences

Labelled messages show less preview. There are eight colours, so two labels can share one, and they can differ from the colours on Fastmail's site.

Someone who files mail in folders sees few chips in the inbox, since filed mail has left it.

## Look at this again when

Fastmail offers label colours to other apps.
