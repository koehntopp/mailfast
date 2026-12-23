# 8. Sign in with OAuth in the browser

Status: accepted, 2026-12-23. Origin: asked for by the owner.

## Context

Version 1.0 asked for an API token, which the user had to create in Fastmail's settings and paste. The owner asked for OAuth.
Fastmail lets native apps register themselves, so no client secret and no approval is needed.

## Decision

`core/OAuth.kt` registers each installation, opens Fastmail's page in a browser tab and gets a code back at `app.mailfast:/oauth`. PKCE makes the code useless to
other apps. `state` and `iss` must both match. The app asks for mail, contacts ([ADR 18](0018-contacts.md)) and lasting access, nothing more.

Rules that must not be broken:

- A refresh token works once. Using one twice makes Fastmail end the sign-in. So only one renewal runs at a time, it cannot be cancelled, and OkHttp may not repeat it.
- The new token is written to disk before it is used. A Keystore key encrypts it (`Vault.kt`).
- The half-done sign-in is stored too, because Android may close the app while the browser is open.

## Rejected

- API token: worked, but clumsy, and the user has to handle a secret.
- A login form or web view inside the app: the app could read the password.
- AppAuth or a similar library: the token rules above are the hard part, and they had to be checked by hand anyway.

## Consequences

If a sign-in ends, the cached mail stays and a banner offers to sign in again. Signing out revokes the access. The cache is not in Android's backups.

A web address owned by the app would guard the return path better than `app.mailfast:`, but needs a domain.

## Look at this again when

Fastmail changes [its rules](https://www.fastmail.com/dev/), or the project gets a domain.
