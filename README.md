# MailFast

MailFast is a mail app for Fastmail on an Android phone. Open it and the inbox is there, because the mail came while the phone
lay in your pocket. A mail app should not make you watch a spinner.

It reads and sends mail, searches, archives, stars, and keeps starred messages at the top of the list. A message and its replies
share one row and one page. It works with Fastmail
and nothing else. It needs Android 10 or later. There is no server of its own between the phone and Fastmail.

<p>
  <img src="docs/screenshots/inbox.png" width="24%" alt="The inbox, with starred messages on top and coloured labels">
  <img src="docs/screenshots/message.png" width="24%" alt="An open message with a PDF below the text">
  <img src="docs/screenshots/pdf.png" width="24%" alt="The PDF opened inside the app">
  <img src="docs/screenshots/dark.png" width="24%" alt="The inbox in dark mode">
</p>

The people and messages in these pictures are made up.

## Install

Download the APK from the [latest release](https://github.com/koehntopp/mailfast/releases/latest) and open it on the phone. Android will ask whether your
browser may install apps. MailFast is not in the Play Store and does not update itself, so look there for new versions.

To be told about new versions, use [Obtainium](https://github.com/ImranR98/Obtainium), an app that installs other apps from the place where they are published. Tap "Add App" in it and
enter `https://github.com/koehntopp/mailfast`. It can also take over a copy of MailFast that is already on the phone.

## Gestures and other things you cannot see

Most of the screen explains itself. These things do not.

<p>
  <img src="docs/screenshots/swipe.png" width="24%" alt="A row of the list pulled to the left, with the archive sign on green behind it">
  <img src="docs/screenshots/select.png" width="24%" alt="Two messages selected, with square boxes and a bar of actions at the bottom">
  <img src="docs/screenshots/conversation.png" width="24%" alt="A conversation: three folded messages, and the newest one open below them">
  <img src="docs/screenshots/turn.png" width="24%" alt="One message sliding out to the left and the next one coming in">
</p>

In the list:

| Do this | and this happens |
| --- | --- |
| Tap the house | You are at the top of the inbox, also from another folder or a search. |
| Tap the folder's name | The list of folders and labels opens. |
| Swipe a message left | It goes to the archive. In the archive it goes to the trash, and in the trash the app asks before it deletes it for good. |
| Swipe a message right | It changes between read and unread. |
| Hold a message | It is selected. Tap others to add them, then choose what to do at the bottom. Untick the last one and the selection ends. |
| Pull the list down | The app asks Fastmail for news at once. You should rarely need this. |
| Go back | A search closes, or another folder gives way to the inbox. |

In an open message:

| Do this | and this happens |
| --- | --- |
| Tap a folded message | It opens. In a conversation the newest message and the unread ones are open already. Tap the sender to fold one again. |
| Swipe left or right | The next or the previous conversation in the list opens. After a search, it is the next or previous result. |
| Tap the sender | All the addresses appear: to, copy and reply. In a conversation they are in the menu next to the date. |
| Tap "Unsubscribe" under the date | The app tells you how it will take you off the mailing list, and does it if you agree. Only mail that says how to leave has this. |
| Pinch a message with a layout of its own | It zooms. A finger then moves around in it; to turn to another message, zoom out or swipe on the sender's line. |
| Tap the first page of a PDF | The whole file opens. |
| Tap the download arrow next to an attachment | The file is saved to the phone's Downloads folder. A name already taken there gets a number. |

After you archive, move or delete a message, "Undo" stands at the bottom for a few seconds. It cannot bring back what you deleted from the trash.

## How the mail gets there first

The screens read only from a database on the phone. The network writes to that database and never talks to the screens, so a slow
connection cannot hold up the list.

`PushService` holds one connection open to Fastmail, which sends a line down it when mail arrives. The app then asks what has
changed since last time and fetches only that. If the connection breaks, `SyncWorker` checks every 15 minutes and starts it again.
The 50 newest inbox messages are stored whole, so you can read them in a tunnel.

When you archive or star a message, the phone changes its own copy at once and puts the change in a queue. The change stays in
the queue until Fastmail answers.

New mail raises a notification with buttons to archive it or mark it as read. While the inbox holds unread mail, the app's icon
carries a dot. You can turn the dot off in the settings.

This has a price. Android demands a standing notice for an app that keeps a connection open, and it may stop the app to save
battery unless you allow it to run. Only you can hide the notice; the app offers it once and
keeps a link to the switch in its settings. Nobody has measured what the connection costs in battery.

## Signing in

Tap "Sign in with Fastmail". Fastmail's own page opens in the browser, you log in there, and the app never sees your password.
It gets a key that works for mail and contacts, and stores it encrypted on the phone. Fastmail has no read-only key
for contacts; the app reads them and never changes them. Signing out asks Fastmail to cancel the key.

The code is in `core/OAuth.kt` and follows [Fastmail's rules for apps](https://www.fastmail.com/dev/).

## Finding recipients

Type part of a name, address, nickname or company in the "To" field. The app looks in your Fastmail contacts and among the people in
your recent mail. Both are on the phone, so this works offline. It does not touch the phone's own address book.

## Sharing to MailFast

MailFast is in Android's share sheet. Share a link, a text or files from another app, and a new message opens with them. Nothing is sent until you tap "Send".

## PDFs

Below its text, a message shows the first page of an attached PDF. Tap it to read the whole file, search it or copy from it. The file is read by a separate
process that cannot reach your mail or the network, because anyone can send you a bad PDF. This needs Android 12 with later updates; older
phones open PDFs in another app.

## Pictures of senders

The app looks for a picture in this order:

1. Gravatar, a public store of portraits. The app sends it a hash of each sender's address: a number worked out from the address.
   Gravatar can match that number to an address it already knows, so it can learn who writes to you.
2. The company's logo, under a standard called BIMI. Fastmail puts the logo in the message. The app shows it only if Fastmail
   says that the sender is real and that the logo has a valid certificate.
3. The icon of the company's website. The app asks the website itself, and only if Fastmail confirmed the sender's domain.
   The company sees that some phone asked for its icon, but not whose. An icon proves less than a logo: a cheat with a
   lookalike domain can copy one.
4. Initials.

If you do not want Gravatar to know, turn off "Sender pictures" in the settings. That turns off the logos and icons too.

## Privacy

Your mail goes from Fastmail to your phone and nowhere else. There are no adverts and no tracking, and the author gets no data from the app. Four things leave the phone besides your
mail: the hashes sent to Gravatar, the requests for website icons, the pictures in a message, which are loaded only if you ask for them, and the request to leave a mailing list, if you confirm it. Signing out deletes
the mail stored on the phone.

## Build

You need the Android SDK, version 37, and JDK 17 or later.

    ./gradlew :app:assembleRelease

The app is then in `app/build/outputs/apk/release`. The build signs it with the debug key of your computer. Use your own key
before you give it to anyone. Android will not install your copy over a released one, because the keys differ.

To publish a version, raise `versionCode` and `versionName`, list the changes in `docs/releases/<version>.md`, and push a tag such as `v1.14`. GitHub then runs the
tests, builds and signs the app, and publishes it.

Gradle cannot lock files on some network shares. If your copy lives on one, add these lines to `gradle.properties`, with folders
on a local disk:

    org.gradle.projectcachedir=/local/folder/gradle
    kotlin.project.persistent.dir=/local/folder/kotlin
    mailfast.buildDir=/local/folder/build

## Test

    ./gradlew :app:testDebugUnitTest

The 42 tests run the real sync code against `tools/mock_jmap.py`, a small mail server that needs `python3`. The same server lets
you try the app without an account:

1. Run `python3 tools/mock_jmap.py`.
2. Run `adb reverse tcp:8099 tcp:8099`.
3. Install the debug build and tap "Use test server".

The mock server is not Fastmail, and a test that passes against it proves only so much. The app has run on an emulator and on one
Pixel. No other phone has been tried.

## Decisions

Why the app is built as it is, and what was turned down, is in [docs/adr](docs/adr/README.md). Read it before you change much.

## Licence

MIT. See [LICENSE](LICENSE).
