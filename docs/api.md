# SendToTV — HTTP API сервера (v1.3)

Базовый URL: `http://<ip-тв>:8570`

## Общее

- Ответы JSON, UTF-8. Ошибки: `{ "error": "<сообщение>" }` с кодом 4xx/5xx.
- Категории: `photos` | `videos` | `audio` | `documents` | `apps` | `links`.
- CORS отключён (с v1.2): веб-клиент открывается с адреса ТВ, нативным клиентам CORS не нужен.
  Иначе любой сайт в браузере пользователя мог бы взять сеанс и управлять ТВ.

## Сеанс: одно управляющее устройство

Читать (список, превью, файлы, `/api/status`, `GET /api/player`) может кто угодно.
Всё, что **меняет** состояние (POST/PUT/DELETE), требует заголовок `X-Session: <token>`.

| Запрос | Описание |
|---|---|
| `POST /api/session` `{clientId, name, takeover?}` | Получить сеанс. `200 {token, timeoutMs}` или `423 {busy, holder, holderIp}`. `takeover: true` — забрать управление у текущего устройства (кнопка «Взять управление») |
| `GET /api/session` (+ `X-Session`, `X-Client`) | Пинг (продлевает сеанс). `{valid, busy, holder, sameDevice, takenOver}`; `takenOver: true` — управление забрали, не перехватывать обратно автоматически |
| `DELETE /api/session` (+ `X-Session`) | Освободить ТВ сразу |

Правила:
- `clientId` — постоянный идентификатор устройства (веб-клиент хранит его в localStorage).
  Повторный запрос с тем же `clientId` выдаёт новый токен, а старый (другая вкладка) перестаёт действовать.
  Если `clientId` нет, устройство определяется по IP.
- Пинг раз в 5 с. Без пинга 15 с сеанс освобождается, и подключается следующее устройство.
- Ответы на изменяющие запросы без сеанса: `401` (ТВ свободен — возьмите сеанс) или `423` (ТВ занят).
- Пока идёт перенос песочницы на другой накопитель, изменяющие запросы получают `503`.

## Эндпоинты

### GET /api/status
```json
{ "name": "Гостиная", "version": "1.1.0", "uptimeSec": 3600, "freeSpaceMb": 5120, "usedBytes": 73400320,
  "browserOpen": false, "counts": { "photos": 3, "videos": 1, "audio": 0, "documents": 2, "apps": 1, "links": 2 },
  "categories": ["photos","videos","audio","documents","apps","links"],
  "session": { "busy": true, "holder": "Chrome на Windows", "holderIp": "192.168.1.5", "sinceSec": 40 } }
```

### GET /api/files?category=<cat>
Список (новые сверху). Поля элемента: `id, category, name, title?, subtitle?, addedAt, addedAtMs,
hasThumb, thumbUrl?`; у файлов — `sizeBytes, mime, rawUrl`; у видео/аудио — `durationMs`;
у фото/видео — `width, height`; у APK — `packageName`; у ссылок — `url`.

### GET /api/files/<id>
Один элемент.

### POST /api/upload/stream?name=<имя>&category=<cat>  ← рекомендуемый способ
Тело запроса — содержимое файла (`Content-Length` обязателен), имя — в URL (UTF-8).
Без ограничения 2 ГБ и без промежуточных копий. Ответ `201` + элемент.
`415` — тип не поддерживается, `413` — на ТВ не хватает места.
Файлы `.srt/.vtt/.ass/.ssa` не создают карточку: они прикрепляются к видео с тем же именем
(`movie.mkv` ← `movie.srt`, `movie.ru.srt`). Ответ: `{ "subtitle": "...", "attachedTo": ["movie.mkv"] }`.

### POST /api/upload (multipart/form-data) — совместимость с v1.0
Поле `file`. Имя файла лучше передать в `?name=` — NanoHTTPD портит кириллицу в multipart.

### POST /api/links
`{ "url": "https://...", "name": "необязательно", "openNow": true }` → `201`.
Заголовок страницы и картинка-превью (og:image) подтягиваются в фоне.

### GET /api/files/<id>/raw
Файл. Поддержка `Range` (в т.ч. `bytes=-N`), `HEAD`; `?download=1` — скачать с именем.

### GET /api/files/<id>/thumb
Превью JPEG 16:9 (фото, кадр видео, обложка аудио/книги, иконка APK, страница документа, картинка ссылки).

### POST /api/files/<id>/show
Показать на ТВ. Тело (необязательно): `{ "player": "exo" | "vlc" }`. Для APK — запуск установки.
Новый файл заменяет открытый просмотрщик (не ложится стопкой). `409` — SendToTV свёрнут на ТВ
(Android 10+ не даёт открыть экран из фона): попросите пользователя открыть приложение.

### DELETE /api/files/<id>  → 204
### DELETE /api/files?category=<cat|all>  → 204

### GET /api/player
Что сейчас на экране ТВ:
```json
{ "active": true, "kind": "video", "id": "a1b2c3", "title": "...", "subtitle": "1080p • 12:04",
  "playing": true, "positionMs": 61000, "durationMs": 724000, "hasNext": true, "hasPrev": false,
  "volume": 7, "maxVolume": 15, "muted": false }
```
`kind`: `video` | `audio` | `photo` | `document` | `browser` (у браузера `title` — заголовок страницы, `subtitle` — адрес).

### POST /api/player  `{ "action": "...", "value": 0 }`
`toggle | play | pause | stop | seek (value=мс) | seekBy (value=±мс) | next | prev |
volumeUp | volumeDown | mute | volume (value=уровень) | home`.
`stop` — закрыть открытое (видео, фото, документ, браузер); `home` — закрыть всё и вернуться на главный экран ТВ.
Для браузера: `prev/next` — назад/вперёд по истории, `reload`.
Для фото: `next/prev`, `toggle` — слайд-шоу. Для документа: `next/prev/up/down/zoomIn/zoomOut/top/bottom`.
`409` — на ТВ ничего не открыто (громкость работает всегда).

### POST /api/remote — пульт браузера ТВ
- `{type:"move", dx, dy}` — сдвинуть курсор (пиксели тачпада);
- `{type:"scroll", dx, dy}` — прокрутка под курсором;
- `{type:"click"}`;
- `{type:"down"}` / `{type:"up"}` — нажать/отпустить (перетаскивание, выделение);
- `{type:"longpress"}` — долгое нажатие («правый клик», контекстное меню);
- `{type:"text", text}` — вставить текст в выбранное поле;
- `{type:"key", key}` — `enter, backspace, tab, escape, up, down, left, right, space, back, forward,
  reload, home, desktop, zoomIn, zoomOut, pageUp, pageDown, toolbar, close`;
- `{type:"open", url}` — открыть адрес (запускает браузер, если закрыт).
`409` — браузер на ТВ закрыт (кроме `open`). Если браузер закрыт, команды `{type:"key"}` с
`up | down | left | right | ok | back | menu | playpause` работают как пульт в интерфейсе SendToTV
(ответ `{ok, mode:"dpad"}`) — веб-клиент так превращает тачпад в пульт.

## Автопоиск (UDP)

- Порт **8571/udp**. Клиент шлёт broadcast `SENDTOTV_DISCOVER`.
- Ответ: `SENDTOTV_HERE|<имя ТВ из настроек>|<ip>|<httpPort>|<версия>`.
- Ожидание клиента: 2 с, 2 попытки, затем ручной ввод IP.

## Веб-страницы

- `GET /` — веб-клиент (`index.html`, `app.css`, `app.js`).
- `GET /viewer.html?id=<id>` — читалка документов (на ТВ открывается с `&tv=1`).
- `GET /start.html` — стартовая страница встроенного браузера.
- `/lib/*` — pdf.js 3.11 (legacy), docx-preview 0.3.3, SheetJS 0.18.5, JSZip 3.10.1, marked 4.3.
- `/icon.svg`, `/favicon.ico`, `/icon.png` — значок вкладки.

## Дополнения 1.3

- GET /api/status возвращает visible, background, screensaver и language (ru или en). Если visible=false, команды показа, домашнего экрана, открытия ссылки с openNow и пульта отвечают 409. При разрешённой фоновой работе отправка без показа доступна.
- screensaver=true означает, что поверх меню показана заставка. GET /api/player при этом возвращает active=false. Опрос не сбрасывает таймер. Первая стрелка, ОК или back через POST /api/remote закрывает заставку без перехода по меню.
- POST /api/upload/stream принимает параметр folder с относительным путём в UTF-8. Используйте URL-кодирование. Пример пути — Album/Day1. Путь до 512 символов, без пустых сегментов, точек в качестве сегмента и обратных слешей. В ответе и индексе поле folder необязательное. Пустая потоковая загрузка возвращает 400.
- GET /api/player для фото дополнительно содержит count, index (начиная с 1) и, если указан, folder. Листание ограничено этой папкой. У документов есть zoomIn, zoomOut, prev и next, у браузера — prev, next и reload. При active=false спрячьте панель. Не подставляйте video при неизвестном kind.
