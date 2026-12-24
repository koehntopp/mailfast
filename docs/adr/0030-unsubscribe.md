# 30. Unsubscribe on the message's own word

Status: accepted, 2026-12-24. Origin: asked for by the owner; the method was chosen while building.

## Context

Mail from a list usually says how to leave it, in the headers `List-Unsubscribe` and `List-Unsubscribe-Post`.

## Decision

Such a message has "Unsubscribe" under its date. The app takes the first of these that the message offers:

1. One request to the sender's server, if the sender promises that this is enough (RFC 8058).
2. A mail to the address given, from the address the list wrote to.
3. The sender's page, in the browser.

Nothing happens before the person confirms. The question names the server or address that will hear from them.

The headers come from a stranger, so the app limits what they can do. The request goes by https to a public address only and follows no redirect. From a
mail link it takes one recipient, a subject and a text, and nothing else. In Spam there is no such button, because the answer would tell the sender that someone
reads this address.

If the request fails, the app says so and offers the page.

## Rejected

- Looking for a link in the text of the message: it would sometimes press the wrong one.
- Archiving or deleting the sender's other mail as well: nobody asked for that.

## Consequences

"Unsubscribed" means that the server said yes. Whether the mail stops is up to the sender. The app forgets which lists were left when it is closed.
It does not check that the headers are covered by a signature, which RFC 8058 asks for.

## Look at this again when

A sender the owner uses often refuses the request.
