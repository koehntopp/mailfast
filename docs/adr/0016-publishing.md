# 16. Public on GitHub under MIT

Status: accepted, 2026-12-23. Origin: asked for by the owner.
Partly changed by [ADR 26](0026-releases.md).

## Context

The code was built for one phone and is of use to others.

## Decision

The repository is [public](https://github.com/koehntopp/mailfast) under the MIT licence. The app file `MailFast.apk` is not in it. The README and commit messages are written in plain words, after Orwell's rules: short words, active
verbs, and what has not been tested said openly.

## Rejected

- GPL-3.0: would keep changed versions open, but asks more of people who reuse a part.
- App files in the repository: they grow the history, and this one has a debug signature.

## Consequences

Do not commit tokens, real mail or local paths. Commits show the author's name and address.

## Look at this again when

The app is offered for download. That needs releases, a signing key and a privacy notice.
