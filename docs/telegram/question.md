# A question to Telegram

A draft for the publisher to send, from the account that owns the api_id. Telegram's API terms name no address for questions. Its apps have
"Ask a Question" in the settings, and <https://telegram.org/support> has a form. Keep the answer: Apple may ask for it.

> Subject: May an app that stores a user's own files use the Telegram API?
>
> Hello,
>
> I am building Kuthuri, an app for Android and iPhone, and would like to know whether it fits your API terms before I publish it.
>
> It lets people keep their own files and photos in a private channel in their own Telegram account, and find them again by folder, tag and
> date. It uses TDLib and its own api_id.
>
> - It is not a messenger. It has no chats, and does not read or change anything outside the one channel it creates.
> - The channel belongs to the user and has no other members. The app cannot share files through Telegram.
> - It says before signing in and in the store that it uses the Telegram API and is not made by Telegram. It uses neither
>   your name nor your logo.
> - It sends one file at a time, waits as long as the API asks, and does not send the same content twice.
> - It has no advertising, sells nothing and collects nothing. No data is used to train AI.
> - Users can put files in a vault, which are encrypted on the device before they are sent.
>
> Your terms offer the API for "Telegram-like messaging applications" and ask for the basic features of your apps to work. My questions are:
>
> 1. May an app use the API if it only stores the user's own files and has no messaging?
> 2. Is there a limit on files, volume or speed that it should keep to?
> 3. Is anything about it, such as the encrypted files, a reason for you to restrict its api_id or its users' accounts?
>
> The source code is at https://github.com/sohailmahmud/Kuthuri.
>
> Thank you,
> [name]
