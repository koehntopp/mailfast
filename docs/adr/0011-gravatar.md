# 11. Sender pictures from Gravatar, fetched ahead

Status: accepted, 2026-12-23. Origin: Gravatar was asked for by the owner; the switch and storage were chosen while building.

## Context

Pictures make a list quicker to read. Asking Gravatar for one tells Gravatar something.

## Decision

The app sends the SHA-256 hash of the address, fetches pictures for the 50 newest inbox messages during sync, and stores them for 14 days, including
the answer "no picture". Others load when they come into view. Order: Gravatar, then company logo, then initials. One switch, "Sender pictures", covers both and deletes what is stored.

## Rejected

- Loading pictures only while scrolling: they would pop in, against [ADR 4](0004-screens-read-the-cache.md).
- Website icons (favicons): they prove nothing about the sender. Changed by [ADR 20](0020-website-icons.md).

## Consequences

Gravatar can match a hash to an address it knows, so it can learn who writes to the user. The switch is on by default, and the settings and README say what it sends.

A Gravatar picture is not proof of identity. It comes before the verified logo, so a forged address can show the real owner's Gravatar.

## Look at this again when

The privacy cost seems too high as a default, or a forged sender with a familiar face becomes a real problem.
