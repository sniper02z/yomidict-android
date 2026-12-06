# YomiDict (Android)

Оффлайн-словарь для Android с нативной поддержкой:
- словарей формата **Yomitan (`format: 3`, `.zip`)**: `JMdict-RU`, `JMnedict-RU`, `KANJIDIC2-RU`, Jitendex, частотных словарей и pitch-accent (`term_meta_bank`);
- оригинального файла **WARODAI (`warodai.txt` / `.zip` с `warodai.txt`)** с парсингом прямо на телефоне в стиль Jitendex (рамки примеров, подсветка слова, спойлеры, кликабельные ссылки `см.`, устойчивые фразы).

## Возможности
- Потоковый импорт `.zip`-словарей Yomitan и оригинального `warodai.txt` в локальную SQLite (с FTS4-индексом).
- Японский деинфлектор (находит словарную форму по спряжениям вроде `食べさせられなかった`).
- Поиск по кандзи, хирагане, катакане, ромадзи и **обратный поиск с русского на японский**.
- Рендер `structured-content` в стиле Jitendex: цветные плашки с подсказками по тапу, рамки примеров, фуригана `<ruby>`, спойлеры `<details>`, кликабельные ссылки `см.` и автоматическая светлая/тёмная тема.
- Разбор кандзи по тапу на иероглиф (`KANJIDIC2-RU`).
- Системное всплывающее окно (`ACTION_PROCESS_TEXT`): выделите японское слово в любом приложении → выберите **YomiDict** в контекстном меню.

## Установка
Скачайте `YomiDict.apk` и нужные словари из раздела [Releases](https://github.com/sniper02z/yomidict-android/releases), установите APK и импортируйте файлы через вкладку **Словари → `+`**.

## Лицензии словарей
- **JMdict / JMnedict / KANJIDIC2** — Electronic Dictionary Research and Development Group (EDRDG), `CC BY-SA 4.0`.
- **Tatoeba** — `CC BY 2.0 FR`.
- **WARODAI** (`warodai.txt`) — оригинальный немодифицированный файл (warodai.ru), `CC BY-NC-ND 3.0`.

