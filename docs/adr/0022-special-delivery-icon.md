# 22. The icon fills its circle with an open envelope

Status: accepted for a trial, 2026-12-23. Origin: asked for by the owner. Replaces [ADR 19](0019-facets-icon.md).

## Context

Facets was a small envelope on a pale ground. Next to the other icons on the owner's home screen it looked weak, because those fill their circle with strong colour.

## Decision

The icon is "Special Delivery": a white letter comes out of a blue envelope on yellow. The envelope runs past the edge, so it fills the lower half of any shape a launcher cuts.
The colours are `#FFC107`, `#0A78CC`, `#00539A`, `#69B3E7` and white.

The themed icon shows the parts in three strengths of one colour. The status bar keeps `ic_mail`, a plain envelope.

## Rejected

Four others that fill the circle: Facets drawn to the edge, a single white fold on blue, a blue envelope on yellow, and a paper plane, which Telegram uses too.

## Consequences

It has more detail than the others, so it suffers most at small sizes.

## Look at this again when

The trial ends. The white fold on blue was the builder's first choice and is the simplest of the five.
