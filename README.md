# DroidCore Messages

A messaging app for Android 10 (LineageOS 17.1) and newer, in Google's Material 3 Expressive style. It does two things:

- **Text anyone.** SMS and MMS to real phone numbers through your SIM card, as the phone's normal SMS app. These aren't encrypted, and your carrier's charges apply.
- **DroidCore chat.** End-to-end encrypted messages between DroidCore accounts, with full-size photos, typing, "Delivered" and "Read".

Every conversation says which of the two it is.

If DroidCore Services is on the phone and signed in, *Continue as* uses that account without a password. With [DroidCore Video](https://github.com/droidcore/corevid) installed, conversations have a video call button.

## What it doesn't do

- **RCS.** Android only lets the phone maker's or carrier's own app use RCS. An app like this one can't, so nothing here is called RCS.
- **Instant background delivery by default.** There is no push server. While the app is closed, chat messages can take 15 minutes or longer. *Instant delivery* in the chat settings checks every few seconds, with a visible notification and more battery use. SMS and MMS don't depend on this.
- **Encrypted groups.** Groups are MMS for now.
- **Moving chats to a new phone.** Encrypted chats stay on the phone that received them.

## Privacy

Encryption is Olm and Megolm from the Matrix project's [crypto library](https://github.com/matrix-org/matrix-rust-components-kotlin). The server passes sealed messages along. It can see who writes to whom and when, but not what. [SECURITY.md](SECURITY.md) has the details and the limits.

There are no ads, trackers or analytics.

## Build

Needs JDK 17 and the Android SDK.

    ./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug

To use a local [account server](https://github.com/droidcore/droidcore-services/tree/main/AccountServer) in a debug build, add `-PstagingApi=http://10.0.2.2:PORT/droidcore-account`. The on-device tests need that server and an emulator where this app is the SMS app:

    ./gradlew :app:connectedDebugAndroidTest -PstagingApi=...

Never test with real accounts or a phone in daily use.

## License

Apache-2.0. See [NOTICE](NOTICE) for other people's work.
