package app.kuthuri.telegram

/** Android's TDLib takes and gives objects as they are. */
internal fun wire(telegram: FakeTelegram): TdClientFactory = telegram
