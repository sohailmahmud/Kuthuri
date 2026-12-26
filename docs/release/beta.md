# Beta

The app has never run on a phone with a real account, so testing goes in steps. Each finds different problems and keeps
the damage small.

| Step | Who | Goes on when |
|---|---|---|
| 1. Developer | One phone, a spare Telegram account | All steps of [manual-test.md](../development/manual-test.md) pass |
| 2. Internal track | 3 to 5 people, 1 week | No lost or unreadable file, no crash without a known cause |
| 3. Closed track | 12 or more people, 14 days | See below |
| 4. Production | Everyone, in steps | |

Google requires step 3 of personal developer accounts made after 13 November 2023: at least 12 testers who stay opted in
for 14 days without a break, before production can even be requested. Invite more, because some will leave. Google then asks what
the testers did and what changed because of them, so write it down as it happens.

Look for testers with different phones: Android 8 to 17, and Samsung, Xiaomi or Oppo besides Pixel, because those stop
background work earlier than others.

## What to tell testers

> Kuthuri keeps files in a private channel in your Telegram account. This is a test version. Keep another copy of everything you
> store with it. Telegram watches accounts that use unofficial apps more closely, so do not use an account you cannot do without.
>
> Please try: signing in, adding and opening files, a photo backup overnight, a second device, and the vault. Update when the
> store offers it.
>
> If something goes wrong, open Settings, About and privacy, then Report a problem, and share the text with what you were doing. It holds no names of
> files. Nothing is sent by itself, so we only know what you tell us.

## Questions that need answers from it

- Do scheduled backups run overnight, and on which phones do they not?
- How long does a first backup of several thousand photos take, and how often does Telegram ask to wait?
- Does anyone's account get restricted? **Stop the test if so**, and ask Telegram.
- Do people understand that files outside the vault are not encrypted?

## Handling reports

- A file that was lost, damaged or shown to the wrong person comes before everything else, and stops the rollout.
- Every fixed bug gets an automated test that failed before.
- Without crash statistics of its own, the app relies on reports and on Android vitals in Play Console. Vitals come only
  from users who agreed to share them with Google.
