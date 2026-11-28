# Privacy in Keyra

[English](PRIVACY.md) | [Русский](PRIVACY.ru.md)

Keyra works with KeePass KDBX databases. You can use the app without an account with the developer. Keyra processes entries, passwords, and the secret keys used to generate one-time passwords on your device. The app has no built-in advertising or analytics services.

You choose where to store your database file. When you connect to a WebDAV server, Keyra sends your credentials to the server you specify and syncs the encrypted KDBX file. The server can see requests for the file and your device’s network address. Use HTTPS to protect the connection. If you select a file from a cloud storage app in the Android file picker, that provider also manages the file transfer.

Keyra uses the camera when you scan a QR code to set up one-time passwords. When you use biometrics for quick unlock, Android performs the biometric check. When you use autofill, Android sends the data you select to the form in the app or browser. When you copy a value, it goes to the system clipboard.

You can turn off sync and autofill and revoke camera access. Clearing Keyra’s app data in Android settings deletes its local data. To remove the database file in your chosen folder, any copies, or files on the server, delete them separately.

You can ask questions about how Keyra works in the project’s issue tracker. Issues are public. Do not attach database files, passwords, or QR codes for one-time passwords. [Contact the developer](https://github.com/PavelBelov/Keyra/issues)
