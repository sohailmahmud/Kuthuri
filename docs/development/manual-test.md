# Manual test with a real account

Automated tests use a scripted Telegram. Before a phase is accepted, run this on a device, preferably with a
spare account.

1. **Sign in** by phone, code and password. Sign out, then sign in by QR code.
2. **Channel:** Telegram shows one private channel, "Kuthuri Storage".
3. **Upload** a photo, a video, an MP3, a GIF and a file with a non-Latin name. Each arrives as a document.
4. **Restore** each one and save it. The app reports it as restored and verified.
5. **Duplicates:** add the same file again (already stored), then a renamed copy (no second upload).
6. **Second device:** sign in elsewhere, or clear the app's data. The same files are listed and restore correctly, and
   no second channel appears.
7. **Interruption:** during an upload of several hundred MB, turn the network off and on, then force-stop the app and
   reopen it. The upload completes and the channel holds one copy.
8. **Revocation:** during an upload, end the session from another Telegram app (Settings, Devices). Kuthuri asks for
   sign-in and explains why. After signing in, the upload completes.
9. **Missing object:** delete a message from the channel, then use Check storage. The file is marked unavailable.
10. **Upgrade:** install the Milestone 01 build, add files, then install this one over it. The files are still listed.
11. **Previews:** add photos taken in portrait and landscape, a HEIC photo and a video. Previews are upright. A second
    device shows them too.
12. **Delete forever:** add a file and a renamed copy, then delete the first for good. The copy still downloads. Delete
    the copy as well, and the document disappears from the channel.
13. **Open:** download a photo and a PDF and open each in another app.
