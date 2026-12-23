# 19. The icon is an envelope of four flat planes

Status: replaced by [ADR 22](0022-special-delivery-icon.md), 2026-12-23. Origin: asked for by the owner. Replaces [ADR 17](0017-icon.md).

## Context

The bolt lasted one evening. On the phone it looked like the sign for a battery or for charging, as ADR 17 had feared.

## Decision

The icon is "Facets", from the same ten drafts: an envelope folded from four flat planes in Fastmail's colours, on pale blue. The flap is
`#FFC107`, the sides are `#0067B9` and `#69B3E7`, the bottom is `#333E48`, and the ground is `#DCECF9`.

The themed icon has gaps between the planes, since it has only one colour. The status bar keeps `ic_mail`, a plain envelope.

## Rejected

- The bolt with a clearer envelope: the bolt itself was the trouble.
- Fastmail's own mark: still theirs. It has two arcs around the envelope, a white side and a yellow wedge at the left. Facets has no arcs, and a
  yellow flap on top.

## Consequences

Colours and folds are close to Fastmail's, so nothing in the app may suggest that Fastmail made it. Buttons and links are still the older
blue, `#007AFF`.

## Look at this again when

Fastmail objects.
