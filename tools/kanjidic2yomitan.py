#!/usr/bin/env python3
"""
kanjidic2yomitan.py — convert KANJIDIC2 (kanjidic2.xml.gz) to a Russian Yomitan kanji dictionary.
Translates English kanji meanings into Russian using an OpenAI-compatible API (or Ollama)
with incremental JSONL caching.
"""
import argparse
import concurrent.futures
import datetime
import gzip
import json
import os
import re
import sys
import threading
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

CYR_RE = re.compile(r'[А-Яа-яЁё]')
CJK_RE = re.compile(r'[\u3040-\u30ff\u3400-\u9fff\uf900-\ufaff]')
MIXED_RE = re.compile(r'[А-Яа-яЁё][A-Za-z]|[A-Za-z][А-Яа-яЁё]')

SYSTEM_PROMPT = (
    "You are a Japanese-to-Russian lexicographer. "
    "Translate each kanji's English keyword meanings into concise Russian kanji meanings (1-3 words each).\n"
    "Input format:  KANJI\\tmeaning1; meaning2; ...\n"
    "Output format: KANJI\\tзначение1; значение2; ...\n"
    "Rules:\n"
    "1. Output ONLY lines in the exact format KANJI<TAB>значение1; значение2; ..., one kanji per line.\n"
    "2. Keep the exact kanji character before <TAB>.\n"
    "3. Write ONLY in Russian Cyrillic (no Chinese/Japanese characters after <TAB>, no English, no explanations)."
)


def parse_kanjidic2(path):
    f_open = gzip.open if path.endswith('.gz') else open
    chars = []
    with f_open(path, 'rb') as f:
        for _, el in ET.iterparse(f, events=('end',)):
            if el.tag != 'character':
                continue
            lit = el.findtext('literal')
            on = [r.text for r in el.findall('.//reading[@r_type="ja_on"]') if r.text]
            kun = [r.text for r in el.findall('.//reading[@r_type="ja_kun"]') if r.text]
            nanori = [n.text for n in el.findall('.//nanori') if n.text]
            meanings = [m.text for m in el.findall('.//meaning') if m.text and 'm_lang' not in m.attrib]
            misc = el.find('misc')
            stats = {}
            tags = []
            if misc is not None:
                sc = misc.findtext('stroke_count')
                if sc:
                    stats['strokes'] = sc
                gr = misc.findtext('grade')
                if gr:
                    stats['grade'] = gr
                    g = int(gr)
                    if g <= 8:
                        tags.append('jouyou')
                    elif g in (9, 10):
                        tags.append('jinmeiyou')
                fr = misc.findtext('freq')
                if fr:
                    stats['freq'] = fr
                jl = misc.findtext('jlpt')
                if jl:
                    stats['jlpt_old'] = jl
            if nanori:
                stats['nanori'] = ' '.join(nanori)
            rad = el.find('.//rad_value[@rad_type="classical"]')
            if rad is not None and rad.text:
                stats['radical'] = rad.text
            chars.append({
                "k": lit,
                "on": " ".join(on),
                "kun": " ".join(kun),
                "tags": " ".join(tags),
                "en": meanings,
                "stats": stats,
            })
            el.clear()
    return chars


def load_cache(path):
    cache = {}
    if not os.path.exists(path):
        return cache
    with open(path, 'r', encoding='utf-8') as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
                if obj.get("k") and obj.get("ru"):
                    cache[obj["k"]] = obj["ru"]
            except Exception:
                pass
    return cache


def call_openai(url, api_key, model, user_msg, timeout=180, max_retries=5):
    endpoint = url.rstrip('/')
    if not endpoint.endswith("/chat/completions"):
        endpoint += "/chat/completions"
    payload = {
        "model": model,
        "messages": [
            {"role": "system", "content": SYSTEM_PROMPT},
            {"role": "user", "content": user_msg},
        ],
        "temperature": 0.1,
    }
    headers = {"Content-Type": "application/json", "User-Agent": "kanjidic2yomitan/1.0"}
    if api_key:
        headers["Authorization"] = f"Bearer {api_key}"
    body = json.dumps(payload).encode('utf-8')
    for attempt in range(max_retries):
        req = urllib.request.Request(endpoint, data=body, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                data = json.loads(resp.read().decode('utf-8'))
            return data["choices"][0]["message"]["content"]
        except urllib.error.HTTPError as e:
            if e.code in (429, 500, 502, 503, 504) and attempt + 1 < max_retries:
                time.sleep(min(30, 1.5 * (2 ** attempt)))
                continue
            raise RuntimeError(f"HTTP {e.code}: {e.read().decode('utf-8', errors='replace')[:300]}") from e
        except Exception:
            if attempt + 1 < max_retries:
                time.sleep(1.5 * (2 ** attempt))
                continue
            raise


LINE_RE = re.compile(r'^\s*(\S)\s*(?:\t|\s{2,})\s*(.+?)\s*$')


def parse_response(raw, expected_keys):
    raw = raw.strip()
    if raw.startswith("```"):
        raw = re.sub(r'^```[^\n]*\n|\n```$', '', raw).strip()
    good = {}
    for line in raw.splitlines():
        m = LINE_RE.match(line)
        if not m:
            continue
        k, rest = m.group(1), m.group(2)
        if k not in expected_keys:
            continue
        parts = [p.strip() for p in re.split(r'[;,]', rest) if p.strip()]
        if not parts:
            continue
        if not any(CYR_RE.search(p) for p in parts):
            continue
        if any(CJK_RE.search(p) or MIXED_RE.search(p) for p in parts):
            continue
        good[k] = parts
    return good


def translate_batch(batch, call_fn):
    expected = {c["k"] for c in batch}
    msg = "\n".join(f"{c['k']}\t{'; '.join(c['en'][:8])}" for c in batch)
    try:
        good = parse_response(call_fn(msg), expected)
    except Exception as ex:
        print(f"\n[warn] batch size={len(batch)} error: {ex}", file=sys.stderr)
        good = {}
    missing = [c for c in batch if c["k"] not in good]
    if missing and len(batch) > 1:
        if len(missing) == len(batch):
            mid = len(batch) // 2
            good.update(translate_batch(batch[:mid], call_fn))
            good.update(translate_batch(batch[mid:], call_fn))
        else:
            good.update(translate_batch(missing, call_fn))
    elif missing and len(batch) == 1:
        try:
            good.update(parse_response(call_fn(f"{missing[0]['k']}\t{'; '.join(missing[0]['en'][:8])}"), expected))
        except Exception:
            pass
    return good


def main():
    ap = argparse.ArgumentParser(description="Convert KANJIDIC2 to Russian Yomitan kanji dictionary")
    ap.add_argument("src", help="kanjidic2.xml.gz")
    ap.add_argument("-o", "--out", default="kanjidic2_ru.zip")
    ap.add_argument("--cache", default="kanjidic_ru_cache.jsonl")
    ap.add_argument("--url", default="https://openrouter.ai/api/v1")
    ap.add_argument("--api-key", default=os.environ.get("OPENAI_API_KEY", ""))
    ap.add_argument("--model", default="google/gemini-2.5-flash-lite")
    ap.add_argument("--workers", type=int, default=12)
    ap.add_argument("--batch-size", type=int, default=40)
    a = ap.parse_args()

    chars = parse_kanjidic2(a.src)
    print(f"parsed {len(chars)} kanji", file=sys.stderr)
    cache = load_cache(a.cache)
    todo = [c for c in chars if c["en"] and c["k"] not in cache]
    print(f"cached={len(cache)}, to_translate={len(todo)}", file=sys.stderr)

    if todo:
        if not a.api_key:
            raise SystemExit("API key required (--api-key)")
        call_fn = lambda msg: call_openai(a.url, a.api_key, a.model, msg)
        batches = [todo[i:i + a.batch_size] for i in range(0, len(todo), a.batch_size)]
        lock = threading.Lock()
        t0 = time.time()
        done = 0
        with open(a.cache, 'a', encoding='utf-8') as out_f:
            def run_one(b):
                nonlocal done
                res = translate_batch(b, call_fn)
                with lock:
                    for c in b:
                        if c["k"] in res:
                            cache[c["k"]] = res[c["k"]]
                            out_f.write(json.dumps({"k": c["k"], "ru": res[c["k"]]}, ensure_ascii=False) + '\n')
                            done += 1
                    out_f.flush()
                    print(f"\rtranslated {done}/{len(todo)} ({time.time() - t0:.1f}s)   ",
                          end="", file=sys.stderr, flush=True)
            with concurrent.futures.ThreadPoolExecutor(max_workers=a.workers) as ex:
                list(ex.map(run_one, batches))
        print(file=sys.stderr)

    today = datetime.date.today().isoformat()
    index = {
        "title": "KANJIDIC2-RU",
        "revision": f"kanjidic2-ru-{today}",
        "format": 3,
        "sequenced": False,
        "author": "EDRDG KANJIDIC2; translated by kanjidic2yomitan.py",
        "url": "https://www.edrdg.org/wiki/index.php/KANJIDIC_Project",
        "description": "Словарь кандзи KANJIDIC2 на русском языке для Yomitan.",
        "sourceLanguage": "ja",
        "targetLanguage": "ru",
    }
    tag_bank = [
        ["jouyou", "class", 0, "Дзёё-кандзи (общеупотребительные)", 0],
        ["jinmeiyou", "class", 0, "Дзиммэйё-кандзи (для имён)", 0],
        ["strokes", "misc", 0, "Количество черт", 0],
        ["grade", "misc", 0, "Класс обучения", 0],
        ["freq", "misc", 0, "Частотность (из газет)", 0],
        ["jlpt_old", "misc", 0, "Уровень JLPT (старый 1-4)", 0],
        ["nanori", "misc", 0, "Чтения в именах (нанори)", 0],
        ["radical", "misc", 0, "Номер ключа (Канси)", 0],
    ]
    rows = []
    for c in chars:
        meanings = cache.get(c["k"], [])
        rows.append([c["k"], c["on"], c["kun"], c["tags"], meanings, c["stats"]])

    with zipfile.ZipFile(a.out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr("index.json", json.dumps(index, ensure_ascii=False, indent=1))
        z.writestr("tag_bank_1.json", json.dumps(tag_bank, ensure_ascii=False, separators=(',', ':')))
        z.writestr("kanji_bank_1.json", json.dumps(rows, ensure_ascii=False, separators=(',', ':')))
    print(f"wrote {len(rows)} kanji ({sum(1 for r in rows if r[4])} with Russian meanings) -> {a.out}",
          file=sys.stderr)


if __name__ == "__main__":
    main()
