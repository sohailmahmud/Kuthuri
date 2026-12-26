# Google Play

Texts and pictures are in `fastlane/metadata/android/en-US`, laid out so that `fastlane supply` or a person can upload them. The
screenshots come from the test `looksRightWithAFullLibrary`, which writes them to `androidApp/build/screenshots/store-*.png`.

The [App Store](app-store.md) has its own. The answers below follow from the code on 23 December 2026 and Google's help pages of that day. The publisher declares them,
so read them before submitting.

## Before the first upload

- **Ask Telegram** whether an app that only stores files may use its API. See the [terms review](../telegram/terms-review.md), and
  [a draft of the question](../telegram/question.md). A no
  after launch would cut users off from their files.
- The package name `app.kuthuri` can never be changed once uploaded.
- The privacy policy needs a public web address. The repository is public, so the page of `docs/legal/privacy-policy.md` on
  GitHub works. A website works too. The app shows the same text under About. An address on GitHub holds the branch's name, so
  settle that name first.
- The support address is shown to everyone. Use one made for this.

## App content

| Question | Answer |
|---|---|
| Category | Tools |
| Ads | No |
| App access | Sign-in is required. Reviewers need a Telegram account they can enter, and the code goes to Telegram, so give them a spare account with two-step verification and explain where the code arrives. If they cannot sign in, the app is rejected. |
| Target age | 18 and over. Telegram's terms ask for 18 in the EU, UK and Australia. |
| Content rating | No user interaction, no shared content: files are seen by their owner only. |
| Account deletion | The app creates no accounts. Explain that signing in uses an existing Telegram account, and how to delete the data: Delete forever, or deleting the channel. |
| Government, finance, health, news | No |

## Data safety

Google counts everything sent off the device as collected, also when it goes to the user's own account and the developer never
sees it. Vault content is exempt, being encrypted end to end.

| Data | Collected | Required | Why |
|---|---|---|---|
| Phone number | Yes | Yes | Account management |
| Email address | Yes | No, only if Telegram asks | Account management |
| User IDs | Yes | Yes | App functionality |
| Photos, videos | Yes | No | App functionality |
| Audio files, files and docs | Yes | No | App functionality |
| Other content: folder and tag names | Yes | No | App functionality |
| Precise location | Yes | No | App functionality: the place inside photos that are backed up |
| Crash logs, diagnostics, analytics | No | | Reports are shared by hand |

- Shared with third parties: no. Files go to Telegram because the user asks for it, after being told on the sign-in screen and
  before photo access. Google exempts such transfers.
- Encrypted in transit: yes, by Telegram's protocol.
- Users can ask for deletion: yes, in the app.

## Photo and video permissions

Declare `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO`, with backup as the core function:

> Kuthuri backs up the user's photos and videos on a schedule to storage in their own Telegram account. It has to find new
> pictures in the folders the user chose while the app is closed. The photo picker gives access only to pictures picked by hand,
> one time, so it cannot do this. The permission is asked for only when the user sets up a photo backup, after a screen that explains
> the use. Everything else in the app works without it.

This is a judgement by Google's reviewers. If they refuse, the backup of chosen folders still works without the permission.

## Foreground service

Declare `FOREGROUND_SERVICE_DATA_SYNC` for "Network transfer: Backup and restore" and "Upload or download":

> Uploads and downloads that the user started, with progress in a notification. If deferred, the user waits for a file they
> asked for. If interrupted, the file continues later from where Telegram has it.

Google wants a video for each. Show a tap on "Start import", and on "Add files", then the notification. "Back up now" uses the
service only up to Android 13. From Android 14 it is a user-initiated data transfer job, which Google's policy allows for transfers
that the user starts. Check whether Play Console asks about it. Google does not accept fully automatic backups as a reason for this
service, so do not show one.

## Checked

- Target API 37; Google requires 36 since 31 August 2026.
- Native code is aligned for 16 KB memory pages.
- Title, descriptions and pictures are within Google's limits, and show the app as it has looked since 24 December 2026.
