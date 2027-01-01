# What the app sends

[По-русски ниже](#что-отправляет-приложение)

Torrento Family has no statistics and no crash reports. It talks to your own storage, asks GitHub about new versions
(**Settings → About** turns that off), and sends an idea when you tell it to.

## Ideas

The light bulb on the main screen lets you say what the app is missing. Only when you press **Send**, the app sends the
recognized text, its language and the version of the app. It sends no recording, nothing about your archive and no identifier of
the device. As in voice search, the speech itself is recognized by the speech service of your device, usually Google's.

The text is stored on a server the author runs on Cloudflare. The author reads it, and Claude, an AI assistant by Anthropic,
gets it to try to make the idea. The result may appear in this public repository, so don't say anything personal. If an idea can't
be sent, it is kept on the device and sent on a later start.

As with any request, the server sees your IP address while it answers. It is used only to limit how often one address may send,
and is neither stored nor logged. The code is in [ideas/](ideas).

Questions: [open an issue](https://github.com/nindzyago/torrento-family/issues).

# Что отправляет приложение

В Torrento Family нет статистики и отчётов о падениях. Приложение обращается к твоему хранилищу, спрашивает у GitHub о новых
версиях (выключается в **Настройки → О приложении**) и отправляет идею, когда ты об этом просишь.

## Идеи

Лампочка на главном экране позволяет сказать, чего не хватает в приложении. Только после нажатия **Отправить** приложение
отправляет распознанный текст, его язык и версию приложения. Запись голоса, сведения об архиве и идентификаторы устройства не
отправляются. Саму речь, как и в голосовом поиске, распознаёт служба на устройстве, обычно от Google.

Текст хранится на сервере автора в Cloudflare. Его читает автор и получает Claude, ИИ-помощник компании Anthropic, чтобы
попробовать сделать задуманное. Результат может появиться в этом открытом репозитории, поэтому не говори ничего личного. Если
отправить не получилось, идея хранится на устройстве и уходит при одном из следующих запусков.

Как при любом запросе, сервер видит IP-адрес, пока отвечает. Он нужен только для того, чтобы ограничить частоту запросов, и не
сохраняется и не пишется в журнал. Код сервера лежит в [ideas/](ideas).

Вопросы: [открой issue](https://github.com/nindzyago/torrento-family/issues).
