# Security

Report problems privately through GitHub's *Report a vulnerability*. Don't include real messages, numbers or passwords.

## Protected

- **Chat contents and photos**, from the server and anyone on the network. Messages use Olm and Megolm. Each photo has its own AES-256-GCM key, which travels inside the encrypted message.
- **Sign-in.** The password is sent once over HTTPS and never stored. The app swaps it for a token that only works for chat, and encrypts that with a key in the Android Keystore. Changing the account password signs every phone out of chat.
- **The first contact.** A stranger's message is a request. They get no receipt, and their photo isn't downloaded, until you accept.

## Not protected

- **SMS and MMS.** Your carrier can read them, and sender numbers can be faked.
- **Who and when.** The server sees which accounts write to each other, when, and roughly how much.
- **A dishonest server**, until you compare codes. The server hands out public keys, so it could add a phone of its own to somebody's account. The app says when a person gets a new phone, and the security code changes. Compare it in person to rule this out.
- **An unlocked or compromised phone.** Chats are stored in the app's private storage, protected by Android's own encryption, and are left out of backups.

The app hasn't had an independent security audit.

## Rules for the code

- Never log contents, numbers, usernames, tokens or keys.
- No cryptography of our own beyond calling AES-GCM for photos and the stored sign-in.
- Links from other apps may fill the message box. Only a person sends.
- Exported components need a permission that only Android holds, must check for DroidCore's own signature, or must be harmless without one.
