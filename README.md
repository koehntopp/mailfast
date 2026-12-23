# MailFast

MailFast is a mail app for Fastmail on an Android phone. Open it and the inbox is there, because the mail came while the phone
lay in your pocket. A mail app should not make you watch a spinner.

It reads and sends mail, searches, archives, stars, and keeps starred messages at the top of the list. It works with Fastmail
and nothing else. It needs Android 10 or later. There is no server of its own between the phone and Fastmail.

## How the mail gets there first

The screens read only from a database on the phone. The network writes to that database and never talks to the screens, so a slow
connection cannot hold up the list.

`PushService` holds one connection open to Fastmail, which sends a line down it when mail arrives. The app then asks what has
changed since last time and fetches only that. If the connection breaks, `SyncWorker` checks every 15 minutes and starts it again.
The 50 newest inbox messages are stored whole, so you can read them in a tunnel.

When you archive or star a message, the phone changes its own copy at once and puts the change in a queue. The change stays in
the queue until Fastmail answers.

This has a price. Android demands a standing notice for an app that keeps a connection open, and it may stop the app to save
battery unless you allow it to run. Nobody has measured what the connection costs in battery.

## Signing in

Tap "Sign in with Fastmail". Fastmail's own page opens in the browser, you log in there, and the app never sees your password.
It gets a key that works for mail alone, and stores it encrypted on the phone. Signing out asks Fastmail to cancel the key.

The code is in `core/OAuth.kt` and follows [Fastmail's rules for apps](https://www.fastmail.com/dev/).

## Pictures of senders

The app looks for a picture in this order:

1. Gravatar, a public store of portraits. The app sends it a hash of each sender's address: a number worked out from the address.
   Gravatar can match that number to an address it already knows, so it can learn who writes to you.
2. The company's logo, under a standard called BIMI. Fastmail puts the logo in the message. The app shows it only if Fastmail
   says that the sender is real and that the logo has a valid certificate.
3. Initials.

If you do not want Gravatar to know, turn off "Sender pictures" in the settings. That turns off the logos too.

## Build

You need the Android SDK, version 37, and JDK 17 or later.

    ./gradlew :app:assembleRelease

The app is then in `app/build/outputs/apk/release`. The build signs it with the debug key of your computer. Use your own key
before you give it to anyone.

Gradle cannot lock files on some network shares. If your copy lives on one, add these lines to `gradle.properties`, with folders
on a local disk:

    org.gradle.projectcachedir=/local/folder/gradle
    kotlin.project.persistent.dir=/local/folder/kotlin
    mailfast.buildDir=/local/folder/build

## Test

    ./gradlew :app:testDebugUnitTest

The 20 tests run the real sync code against `tools/mock_jmap.py`, a small mail server that needs `python3`. The same server lets
you try the app without an account:

1. Run `python3 tools/mock_jmap.py`.
2. Run `adb reverse tcp:8099 tcp:8099`.
3. Install the debug build and tap "Use test server".

The mock server is not Fastmail, and a test that passes against it proves only so much. The app has run on an emulator and on one
Pixel. No other phone has been tried.

## Licence

MIT. See [LICENSE](LICENSE).
