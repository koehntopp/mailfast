# 1. Record decisions in ADRs

Status: accepted, 2026-12-23. Origin: asked for by the owner.

## Context

The code shows what the app does. It does not show what was tried, refused or left untested.

## Decision

Each decision that would be costly to undo, or that a newcomer might undo by mistake, gets a numbered file in `docs/adr`. An
accepted record is not rewritten. A new record replaces it, and the old one gets the status "replaced by" and a link.
Small corrections of fact are allowed.

"Origin" says whether the owner asked for the thing or whether it was chosen while building. The second kind was never argued over,
so question it more freely.

## Rejected

- One long design document. It goes stale as a whole, and nobody can tell which part.

## Consequences

A change that goes against a record needs a new record in the same commit.

## Look at this again when

The records stop being read.
