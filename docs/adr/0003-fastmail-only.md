# 3. Talk to Fastmail directly over JMAP, with no server of our own

Status: accepted, 2026-12-23. Origin: Fastmail and JMAP were asked for by the owner; no server was chosen while building.

## Context

JMAP is Fastmail's own protocol. It can batch calls, report changes since a known state, and push events over an open connection.

## Decision

The phone speaks JMAP to `api.fastmail.com`. No server of ours sees mail or tokens. Only Fastmail is supported.

## Rejected

- IMAP and SMTP: more round trips, no common change log, weaker push.
- Other JMAP servers: possible later, but sign-in ([ADR 8](0008-oauth-sign-in.md)) and company logos
  ([ADR 12](0012-company-logos.md)) rely on how Fastmail behaves.

## Consequences

Nothing to host, pay for or have broken into. Push must come over a connection the phone holds itself
([ADR 5](0005-background-delivery.md)).

## Look at this again when

Someone needs a second provider or several accounts. The cache and `Repo` hold one account.
