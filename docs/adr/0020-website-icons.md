# 20. Icons from the sender's website, as a last resort

Status: accepted, 2026-12-23. Origin: the owner missed pictures that Fastmail's web app shows; the source and rules were chosen while building.
Changes [ADR 11](0011-gravatar.md), which had rejected website icons.

## Context

Kleinanzeigen publishes a logo without a certificate, so [ADR 12](0012-company-logos.md) refuses it. Paprcuts publishes none. The web app shows both.

Its code, read on this date, tries the BIMI logo, the contact's photo, Gravatar, and last `www.fastmailcdn.com/avatar/<domain>`, Fastmail's own store of company icons.
That store answered 403 to every plain request, so it seems meant for Fastmail's own pages only.

## Decision

After Gravatar and the verified logo, the app shows the icon of the sender's website. `SiteIcons.kt` asks the website itself: first `/apple-touch-icon.png`, then the
icons the home page names, then `/favicon.ico`.

- Fastmail must have confirmed the sender's domain: DMARC passed, or there is no policy and the same company signed the message.
- Mail providers such as Gmail are left out. Their logo would say nothing about the writer.
- Only the main domain is asked, only for inbox mail, and only if there is no other picture. The answer is kept for 14 days.
- HTTPS only, no addresses inside the home network, and limits on size.

## Rejected

- Fastmail's store, by posing as the web app: the refusal is Fastmail's to make.
- An icon service such as Google's or DuckDuckGo's: one more company would learn who writes to the user.
- Accepting logos without a certificate: the website's icon covers the same companies.

## Consequences

An icon proves less than a verified logo. Someone with a lookalike domain can put a bank's icon on their website. The web app has the same weakness.

The company's web server sees a request from the phone's network address. It cannot tell which customer or message caused it, unless a sender uses a whole domain for one person.

Pictures can differ from those in the web app. Contact photos are still not used.

## Look at this again when

Fastmail opens its store to other apps, or forged senders with real icons turn up.
