# 12. Company logos only on Fastmail's word

Status: accepted, 2026-12-23. Origin: BIMI was asked for by the owner; the rules were chosen while building.

## Context

BIMI lets a company publish a logo for its mail. A logo looks like a seal of approval, so showing one on a forged message is worse than showing none.

Fastmail checks BIMI on arrival. It writes the verdict into `Authentication-Results` and the logo into `BIMI-Indicator`, and removes copies the sender put there.
This was read from [Fastmail's published filter](https://github.com/fastmail/authentication_milter) and [a real message](https://github.com/shotacure/MailAuthInfoViewer/issues/14).

## Decision

`core/Bimi.kt` accepts a logo only if all of this holds:

- The verdict is in the first run of `Authentication-Results` headers, from one host under `messagingengine.com`. Later ones may be forged.
- DMARC passed for the domain in From, and there is one sender.
- BIMI passed with a valid certificate (`policy.authority=pass`), for that domain or a parent of it.

The app draws the logo once and stores it as a PNG.

## Rejected

- Looking up DNS and downloading the logo: the first plan. It tells others who writes to the user, and Fastmail has already done the work.
- Logos without a certificate: anyone could publish PayPal's logo for a lookalike domain.

## Consequences

Companies without a certificate get no logo from their mail. When checked, Spotify was one. Since [ADR 20](0020-website-icons.md) they show their website's icon.

Drawing uses AndroidSVG 1.4, an old library, with XML entities switched off. The logos were tested with real files on a mock server, not yet confirmed on the owner's own mail.

## Look at this again when

Logos are missing on mail that should have them: Fastmail may have changed its headers.
