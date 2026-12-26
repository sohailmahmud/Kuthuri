# Review against Telegram's terms

Read on 23 December 2026: the [API terms](https://core.telegram.org/api/terms), the
[terms of service](https://telegram.org/tos) and
[how to get an api_id](https://core.telegram.org/api/obtaining_api_id). This is an engineer's reading, not legal advice.

**Result:** the app meets every rule that can be met in code. One question can only be answered by Telegram, and should be
asked before publishing: whether an app that stores files but is no messenger is allowed at all.

## The open question

[A draft to send](question.md) is ready.

- The API is offered "to create Telegram-like messaging applications". Rule 1.3 says "all the basic features of the main
  Telegram apps" must function correctly in a client. Kuthuri has no chats, so read strictly it does not comply. Nothing
  in the terms forbids storing files, and Telegram itself advertises "unlimited cloud storage", but that describes its own
  apps.
- If Telegram objects, rule 4 gives 10 days to fix it. After that it can block the api_id and ask the app stores to remove the
  app. Every user would then be unable to reach their files through Kuthuri, though not through Telegram's own apps.
- Accounts that sign in with unofficial apps are "automatically put under observation", and abuse leads to a ban. A user who
  loses their account loses their files. The app and its store page must never promise permanence or unlimited space.

## Rule by rule

| Rule | State |
|---|---|
| 1.1 Privacy, security guidelines | TDLib does all communication. The session stays on the device. Nothing is sent anywhere else. |
| 1.3 No content that forces others to install the app | Met: only the user's own channel is written to. Ordinary files open in any Telegram app. Vault files do not, and nobody else receives them. |
| 1.4 No actions without the user's knowledge | Met: the channel is announced at sign-in. Read marks, online status and other people's chats are not touched. |
| 1.5 No AI training on Telegram data | Met: there is none. Any later face recognition or smart search has to be checked against this first. |
| 2.1 Own api_id | **To do by the publisher.** Each phone number gets one. Builds without one do not connect. |
| 2.2 Say that the app uses the Telegram API | Met in the app, on the sign-in screen. The store description says so in its second paragraph. |
| 2.3, 2.4 Name and logo | Met: neither is used in the app's name or icon. |
| 3.1, 3.2 Monetisation | None. If that changes, the store description has to say how. |
| 3.3 Sponsored messages | Does not apply: other people's channels are never shown. |
| Terms of service: 18 or older in the EU, UK and Australia | Set the store's target age to 18 and over. See [store.md](../release/store.md). |

## Limits the app keeps to

- Waiting times that Telegram asks for are respected, one transfer runs at a time, and content is not sent twice.
- Files are at most 2,097,152,000 bytes, the limit for accounts without Premium.
