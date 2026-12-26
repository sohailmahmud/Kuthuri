# Manual test with a real account

Automated tests use a scripted Telegram. Before a phase is accepted, run this on a device, preferably with a
spare account.

1. **Sign in** by phone, code and password. Sign out, then sign in by QR code.
2. **Channel:** Telegram shows one private channel, "Kuthuri Storage".
3. **Upload** a photo, a video, an MP3, a GIF and a file with a non-Latin name. Each arrives as a document.
4. **Restore** each one and save it. The app reports it as downloaded and checked.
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
14. **Sync:** with two devices signed in to one account, make folders, move, rename and tag on one. The other follows
    within seconds while open. Reinstall one: everything comes back organised as before.
15. **Offline edits:** put both in airplane mode, rename one file differently on each, and reconnect. Both show the
    later name.
16. **Conflict:** offline on both, add a new version of one file on each, and reconnect. Both devices ask for a choice.
    Choose on one; the other follows, and all versions still download.
17. **Upgrade with folders:** install the Phase 3 build, organise files, then install this one over it. The
    organisation is kept and reaches a second device.
18. **Photo backup:** in Backup, add the Camera folder and save. Photos arrive under Backups, and one taken with location
    on still has it after downloading. Take another and choose Back up now: only that one is sent.
    On Android 14 or later leave the app during a long one: it goes on, shows its progress in a notification, and still does after
    seven hours. Stop it from the list of active apps: the next scheduled backup sends the rest.
19. **Conditions:** with Wi-Fi only on, start a backup and switch to mobile data. It stops and says it is waiting, then
    continues on Wi-Fi without sending anything twice.
20. **Schedule:** leave the phone overnight, charging, after taking photos. They are backed up without opening the app.
    Restart the phone and check that a later run still happens.
21. **Folder backup:** add a folder, back up, edit a file in it and back up again. The file has two versions. Delete it
    on the phone and back up: it stays in the library.
22. **Limited access:** on Android 14 or later allow only some photos. The backup screen says so. Withdraw access in the
    system settings: the history says that access was refused, and nothing is deleted.
23. **Reinstall with backup:** clear the app's data and set up the same backup. No photo is sent again.
24. **Vault:** create a vault and add a photo, a video and a PDF. In the Telegram app the documents have no name or preview
    and do not open. In Kuthuri they open, and a saved copy equals the original.
25. **Vault on a second device:** it asks for the password. The recovery key also works, and then asks for a new password,
    which the first device needs from then on.
26. **Vault locking:** leave the app for over a minute, and the vault is locked. It does not show in the list of recent
    apps. Turn on fingerprint unlocking and try it; then add a fingerprint to the phone, and the password is needed again.
27. **Photos:** the timeline shows photos under the month they were taken. Scroll through several thousand without stutter.
28. **Sharing:** select three photos and share them to another app, which receives all three.
29. **Appearance:** choose dark while the phone is light. The clock and battery at the top stay readable.
30. **Google Photos:** import a real Takeout of several parts together. Albums are folders, and the timeline shows the photos
    in the right months. Force-stop the app halfway: the import continues and sends nothing twice.
31. **Telegram chat:** export a chat from Telegram Desktop as JSON with files, and import its folder. Files have their
    original names and dates.
32. **Full phone:** fill the storage until less than 100 MB is left. Adding a file and downloading one are refused with a clear
    message, and a backup says that space is missing. Make room, and all of it works again.
33. **Shared channel:** in the Telegram app, give the storage channel a public link and restart Kuthuri. It refuses and explains.
    Remove the link and choose Retry: all files are there.
34. **Largest file:** store and restore a file of just under 2 GB. One slightly over is refused.
35. **Update:** install an older build, add files, folders and a backup, then install the new one over it. All are still there.
36. **Large text:** choose the largest font and display size in the system settings. Every button can be reached and read.
37. **Release from the store:** install the internal test version from Google Play and repeat steps 1 to 5. It starts, signs in
    and transfers. This is the only check of the minified app and of TDLib built from source.
38. **Reporting:** About opens before and after signing in. The report names no file and can be shared.
39. **Viewer:** open a photo, swipe to others, pinch and tap twice to enlarge, and turn the phone. It becomes sharp once the
    original is there. A video plays.
40. **Going on in the background, iOS 26:** start a backup of several hundred photos with Back up now and leave the app. The system shows
    its progress, and it goes on. End it there: the app goes on with it when it is open, and nothing is sent twice. Turn off Wi-Fi during
    another: the display ends, and the backup goes on once there is Wi-Fi.
41. **TalkBack:** go through every tab, a sheet, the viewer and the vault. Each button says what it does, and nothing behind
    an open sheet is read.
