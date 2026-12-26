# App Store

Texts are in `fastlane/metadata/en-US`, laid out so that `fastlane deliver` or a person can upload them. They are within Apple's limits
of 30 characters for the name and subtitle, 100 for the keywords, 170 for the promotional text and 4,000 for the rest.

The answers below follow from the code and from Apple's pages on 26 December 2026. The publisher declares them, so read them before
submitting. Those marked **to decide** are a judgement about law or about Apple, and not the code's to answer.

## Before the first upload

- **Ask Telegram** whether an app that only stores files may use its API. [A draft](../telegram/question.md) is ready. Apple's rule 5.2.2
  wants an app that uses another service to be "specifically permitted to do so", and may ask for proof.
- An Apple Developer membership, and an iPhone to test on. Nothing here has run on one yet.
- The identifier `app.kuthuri` can never be changed once an app is made with it.
- A support address, which everyone can see, and a public address for the privacy policy, as for [Google Play](store.md).

## Review

| Question | Answer |
|---|---|
| Category | Utilities, then Productivity |
| Sign-in (2.1) | Required. Give reviewers a spare Telegram account with two-step verification, and say where its code arrives. If they cannot sign in, the app is rejected. |
| Another way to sign in (4.8) | Not needed for "a client for a specific third-party service" whose users sign in to their account there to reach their content. That is what this is. |
| Account deletion (5.1.1) | The app creates no accounts. Deleting what it stored: Delete forever in the trash, or deleting the channel. |
| Content rights | Contains no content of others. |
| Age rating | Nothing in the questionnaire applies: files are seen by their owner only. Choose 18+ by hand all the same, because Telegram's terms ask for 18 in the EU, the UK and Australia. |
| Background work (2.5.4) | `fetch` and `processing`, for the backup the user set up. From iOS 26 a backup that the user starts may go on with a progress display. |

Text for the reviewer:

> Kuthuri keeps the user's files in a private channel in their own Telegram account. It is a client for Telegram, so it needs a Telegram
> account and has no accounts of its own. Sign in with the phone number and password given here. The code arrives [say where].
>
> To see it work: add a file with + in Files, open Photos, and create a vault. To see a backup: Settings, Backup, Add a backup, choose an
> album, then Back up now. The app asks for access to photos only there.
>
> Files go to Telegram only because the user adds or backs them up. This is said before signing in and before access to photos.

## Privacy

Apple counts data as collected if it leaves the device and the developer or a partner whose code is in the app can keep it. The developer
gets nothing, but Telegram keeps the files and its library is in the app, so the careful answer is yes. Vault content is not counted,
because nobody but the user can read it.

| Data | Purpose | Linked to the user | Tracking |
|---|---|---|---|
| Phone number, user ID | App functionality | Yes | No |
| Email address, if Telegram asks for it | App functionality | Yes | No |
| Photos or videos, audio data | App functionality | Yes | No |
| Other user content: other files, names of folders and tags | App functionality | Yes | No |
| Precise location: the place inside photos that are backed up | App functionality | Yes | No |

`PrivacyInfo.xcprivacy` says the same. Diagnostics are not collected: a report is shared by hand.

## Encryption: to decide

- The app encrypts. Besides what is part of iOS it has Argon2id for the vault's password, and Telegram's library with OpenSSL.
- The vault uses standard methods: AES-256-GCM from iOS, and Argon2id (RFC 9106).
- Telegram's protocol, MTProto, is published but is Telegram's own. It is built from AES, RSA, Diffie-Hellman and SHA-256. Whether Apple's
  form calls that "standard" or "proprietary" decides what is needed: for standard methods that are not part of iOS, a French declaration
  if the app is sold in France; for proprietary ones, also a classification by the US authorities (CCATS). Ask Apple or a lawyer.
- Leaving France out of the first release avoids the French declaration.
- Then set `ITSAppUsesNonExemptEncryption` in `iosApp/project.yml`, so that the question does not come with every upload.

## Screenshots

At least one is needed for an iPhone, at 1179 × 2556 or 1206 × 2622 pixels, and one for a 13-inch iPad, at 2064 × 2752 or 2048 × 2732, without
transparency. `SampleTests` takes pictures of the filled app on both, which the iOS workflow keeps as `screenshots`. Check their size
before using them, and take the ones for the store from a release build.
