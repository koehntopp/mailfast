# Decisions

What was decided for MailFast, why, and what was turned down. Read the records that touch your change before you make it.
[ADR 1](0001-record-decisions.md) says how they work.

| No. | Decision | Origin |
| --- | --- | --- |
| 1 | [Record decisions in ADRs](0001-record-decisions.md) | owner |
| 2 | [Native Android with Kotlin and Compose, and few libraries](0002-native-android.md) | both |
| 3 | [Talk to Fastmail directly over JMAP, with no server of our own](0003-fastmail-only.md) | both |
| 4 | [Screens read only from the cache on the phone](0004-screens-read-the-cache.md) | both |
| 5 | [Hold a push connection open in a foreground service](0005-background-delivery.md) | both |
| 6 | [Sync only what changed, and know where the cache has gaps](0006-sync-by-difference.md) | building |
| 7 | [Apply changes at once and queue them for the server](0007-queue-of-changes.md) | building |
| 8 | [Sign in with OAuth in the browser](0008-oauth-sign-in.md) | owner |
| 9 | [Show HTML mail in a locked-down web view](0009-showing-html-mail.md) | building |
| 10 | [One list, no bottom menu, favourites on top](0010-list-layout.md) | owner |
| 11 | [Sender pictures from Gravatar, fetched ahead](0011-gravatar.md) | both |
| 12 | [Company logos only on Fastmail's word](0012-company-logos.md) | both |
| 13 | [Notifications, and an unread dot carried by the standing notice](0013-notifications-and-dot.md) | both |
| 14 | [Test the real sync code against a small mock server](0014-test-against-a-mock.md) | building |
| 15 | [Build output off the network share, and pinned versions](0015-build-and-toolchain.md) | building |
| 16 | [Public on GitHub under MIT](0016-publishing.md) | owner |
| 17 | [The icon is a bolt through an envelope](0017-icon.md) (replaced by 19) | owner |
| 18 | [Find recipients in Fastmail's contacts, kept on the phone](0018-contacts.md) | both |
| 19 | [The icon is an envelope of four flat planes](0019-facets-icon.md) (replaced by 22) | owner |
| 20 | [Icons from the sender's website, as a last resort](0020-website-icons.md) | both |
| 21 | [Labels are set from the message, one at a time](0021-labels.md) | both |
| 22 | [The icon fills its circle with an open envelope](0022-special-delivery-icon.md) | owner |
| 23 | [Show PDFs in the app, read by a separate process](0023-pdfs-in-the-app.md) | both |
| 24 | [Rows with a coloured bar and a small sender picture](0024-list-rows.md) | owner |
| 25 | [Labels stand at the end of the preview line](0025-labels-in-the-list.md) | owner |
| 26 | [GitHub builds, signs and publishes releases](0026-releases.md) | owner |
| 27 | [Take what other apps share](0027-share-sheet.md) | both |
| 28 | [Swipe between messages](0028-swipe-between-messages.md) | both |
| 29 | [Conversations share a row and a page](0029-conversations.md) | both |
| 30 | [Unsubscribe on the message's own word](0030-unsubscribe.md) | both |

"Owner" means the owner asked for it. "Building" means it was chosen while building and nobody has argued it out. "Both" means the
owner set the goal and the method was chosen while building.

## Not settled

These were left open. Each needs an answer before the work it blocks.

| Question | Blocks |
| --- | --- |
| What does the open connection cost in battery? | Calling [ADR 5](0005-background-delivery.md) proven |
| Do company logos show on the owner's own mail? | Calling [ADR 12](0012-company-logos.md) proven |
| Should a verified logo come before Gravatar? | Nothing, but see the risk in [ADR 11](0011-gravatar.md) |
| Several accounts, sending offline? | Each changes the cache; decide before building on it |

## Template

    # N. Title

    Status: proposed | accepted | replaced by [ADR N](file.md), date. Origin: who wanted it.

    ## Context
    ## Decision
    ## Rejected
    ## Consequences
    ## Look at this again when
