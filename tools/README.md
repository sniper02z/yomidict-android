# Конвертеры и переводчики словарей для Yomitan / YomiDict

- `warodai2yomitan.py` — конвертация WARODAI (`warodai.txt`) и переведённого JMdict в формат Yomitan (`format: 3`) с плашками из `JMdict_e.gz`, примерами из `tatoeba_jp_ru.jsonl` и спойлерами `Ещё N примеров`.
- `translate_jmdict.py` — пакетный переводчик JMdict через локальный Ollama или OpenAI-совместимый API (OpenRouter / DeepSeek / Gemini) с кэшированием по ID.
- `kanjidic2yomitan.py` — конвертация и перевод `kanjidic2.xml.gz` в словарь кандзи `kanjidic2_ru.zip`.
- `jmnedict2yomitan.py` — гибридная конвертация `JMnedict.xml.gz` (транслитерация по Поливанову + перевод описаний через LLM) в `jmnedict_ru.zip`.

## Примеры команд
```powershell
# Сборка WARODAI с плашками из JMdict
python warodai2yomitan.py warodai.txt --jmdict JMdict_e.gz --title "WARODAI" -o warodai_yomitan.zip

# Сборка полного JMdict-RU с примерами из Tatoeba
python warodai2yomitan.py warodai.txt --jmdict JMdict_e.gz --jmdict-ru jmdict_ru_cache.jsonl --examples tatoeba_jp_ru.jsonl --only-jmdict-ru --title "JMdict-RU" -o jmdict_ru_full.zip

# Сборка KANJIDIC2-RU из готового кэша
python kanjidic2yomitan.py kanjidic2.xml.gz -o kanjidic2_ru.zip --cache kanjidic_ru_cache.jsonl

# Сборка JMnedict-RU из готового кэша
python jmnedict2yomitan.py JMnedict.xml.gz -o jmnedict_ru.zip --cache jmnedict_ru_cache.jsonl
```
