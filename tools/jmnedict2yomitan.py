#!/usr/bin/env python3
"""
jmnedict2yomitan.py — convert JMnedict (JMnedict.xml.gz) to a Russian Yomitan dictionary.
Uses deterministic Polivanov transliteration for pure Japanese names/places/surnames (0 tokens)
and translates entries with English descriptions/annotations (organizations, works, events,
persons with notes, etc.) via an OpenAI-compatible API with JSONL caching.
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

S_PILL_BASE = {"fontSize": "0.75em", "fontWeight": "bold", "padding": "0.1em 0.35em",
               "borderRadius": "0.3em", "color": "white", "marginRight": "0.25em",
               "verticalAlign": "text-bottom", "cursor": "help", "wordBreak": "keep-all",
               "fontStyle": "normal"}

NAME_PILLS = {
    "surname": ("фам.", "фамилия", "#565656"),
    "fem": ("жен.имя", "женское имя", "#7a4fa3"),
    "masc": ("муж.имя", "мужское имя", "#3b6ea8"),
    "given": ("имя", "личное имя", "#565656"),
    "person": ("перс.", "имя и фамилия человека", "#3b6ea8"),
    "unclass": ("имя/назв.", "имя или название", "#565656"),
    "place": ("мест.", "географическое название", "#2e7d6b"),
    "station": ("станц.", "железнодорожная станция", "#2e7d6b"),
    "company": ("комп.", "название компании", "#b5651d"),
    "organization": ("орг.", "название организации", "#b5651d"),
    "work": ("произв.", "название произведения", "#7a4fa3"),
    "product": ("прод.", "название продукта / бренда", "#b5651d"),
    "serv": ("сервис", "транспортная линия / сервис", "#2e7d6b"),
    "ev": ("соб.", "историческое или культурное событие", "#7a4fa3"),
    "char": ("персонаж", "вымышленный персонаж", "#7a4fa3"),
    "fict": ("вымышл.", "вымышленное название", "#7a4fa3"),
    "dei": ("бож.", "божество", "#7a4fa3"),
    "myth": ("миф.", "мифологическое имя", "#7a4fa3"),
    "leg": ("лег.", "легендарное имя", "#7a4fa3"),
    "doc": ("док.", "документ / памятник письменности", "#7a4fa3"),
    "obj": ("объект", "объект / предмет", "#565656"),
    "creat": ("сущ.", "существо", "#565656"),
    "ship": ("судно", "название корабля", "#3b6ea8"),
    "group": ("группа", "группа", "#b5651d"),
    "relig": ("рел.", "религиозное название", "#7a4fa3"),
}

LLM_TYPES = {"company", "organization", "work", "product", "serv", "ev", "char", "fict",
             "dei", "myth", "leg", "doc", "obj", "creat", "ship", "group", "relig"}

EN_HINT_RE = re.compile(
    r'[()\[\]/,]|\b(?:of|the|and|in|at|for|by|to|on|University|College|School|Station|Line|Bridge|'
    r'Temple|Shrine|Castle|Park|River|Mountain|Mount|Lake|Island|Prefecture|City|Town|Village|'
    r'Bank|Corp|Corporation|Company|Ltd|Inc|Museum|Hospital|Airport|Hotel|Tower|Hall|Group)\b',
    re.I
)

# --------------------------------------------------------------------------- Polivanov

KANA_MAP = {
    'あ': 'а', 'い': 'и', 'う': 'у', 'え': 'э', 'お': 'о',
    'か': 'ка', 'き': 'ки', 'く': 'ку', 'け': 'кэ', 'こ': 'ко',
    'さ': 'са', 'し': 'си', 'す': 'су', 'せ': 'сэ', 'そ': 'со',
    'た': 'та', 'ち': 'ти', 'つ': 'цу', 'て': 'тэ', 'と': 'то',
    'な': 'на', 'に': 'ни', 'ぬ': 'ну', 'ね': 'нэ', 'の': 'но',
    'は': 'ха', 'ひ': 'хи', 'ふ': 'фу', 'へ': 'хэ', 'ほ': 'хо',
    'ま': 'ма', 'み': 'ми', 'む': 'му', 'め': 'мэ', 'も': 'мо',
    'や': 'я', 'ゆ': 'ю', 'よ': 'ё',
    'ら': 'ра', 'り': 'ри', 'る': 'ру', 'れ': 'рэ', 'ろ': 'ро',
    'わ': 'ва', 'ゐ': 'и', 'ゑ': 'э', 'を': 'о', 'ん': 'н',
    'が': 'га', 'ぎ': 'ги', 'ぐ': 'гу', 'げ': 'гэ', 'ご': 'го',
    'ざ': 'дза', 'じ': 'дзи', 'ず': 'дзу', 'ぜ': 'дзэ', 'ぞ': 'дзо',
    'だ': 'да', 'ぢ': 'дзи', 'づ': 'дзу', 'дэ': 'дэ', 'ど': 'до',
    'ば': 'ба', 'び': 'би', 'ぶ': 'бу', 'べ': 'бэ', 'ぼ': 'бо',
    'ぱ': 'па', 'ぴ': 'пи', 'ぷ': 'пу', 'ぺ': 'пэ', 'ぽ': 'по',
    'きゃ': 'кя', 'きゅ': 'кю', 'きょ': 'кё',
    'しゃ': 'ся', 'しゅ': 'сю', 'しょ': 'сё',
    'ちゃ': 'тя', 'ちゅ': 'тю', 'ちょ': 'тё',
    'にゃ': 'ня', 'にゅ': 'ню', 'にょ': 'нё',
    'ひゃ': 'хя', 'ひゅ': 'хю', 'ひょ': 'хё',
    'みゃ': 'мя', 'みゅ': 'мю', 'みょ': 'мё',
    'りゃ': 'ря', 'りゅ': 'рю', 'りょ': 'рё',
    'ぎゃ': 'гя', 'ぎゅ': 'гю', 'ぎょ': 'гё',
    'じゃ': 'дзя', 'じゅ': 'дзю', 'じょ': 'дзё',
    'ぢゃ': 'дзя', 'ぢゅ': 'дзю', 'ぢょ': 'дзё',
    'びゃ': 'бя', 'びゅ': 'бю', 'びょ': 'бё',
    'ぴゃ': 'пя', 'ぴゅ': 'пю', 'ぴょ': 'пё',
    'ふぁ': 'фа', 'ふぃ': 'фи', 'ふぇ': 'фэ', 'ふぉ': 'фо',
    'うぃ': 'ви', 'うぇ': 'вэ', 'うぉ': 'во',
    'てぃ': 'ти', 'でぃ': 'ди', 'ヴ': 'ву',
    'ぁ': 'а', 'ぃ': 'и', 'ぅ': 'у', 'ぇ': 'э', 'ぉ': 'о',
}


def kata2hira(s):
    return ''.join(chr(ord(c) - 0x60) if 'ァ' <= c <= 'ヶ' else c for c in s)


def kana_to_polivanov(s):
    h = kata2hira(s)
    out = []
    i = 0
    n = len(h)
    while i < n:
        c = h[i]
        if c in '・･ ':
            out.append(' ')
            i += 1
            continue
        if c in 'っッ':
            if i + 1 < n:
                nxt = KANA_MAP.get(h[i + 1:i + 3]) or KANA_MAP.get(h[i + 1], '')
                if nxt:
                    if nxt.startswith('т'):
                        out.append('т')
                    elif nxt.startswith('дз'):
                        out.append('д')
                    else:
                        out.append(nxt[0])
            i += 1
            continue
        if c == 'ー':
            i += 1
            continue
        if c == 'ん':
            if i + 1 < n:
                nxt = KANA_MAP.get(h[i + 1], '')
                if nxt and nxt[0] in 'бпм':
                    out.append('м')
                    i += 1
                    continue
            out.append('н')
            i += 1
            continue
        if i + 1 < n and h[i:i + 2] in KANA_MAP:
            out.append(KANA_MAP[h[i:i + 2]])
            i += 2
            continue
        if c in KANA_MAP:
            out.append(KANA_MAP[c])
            i += 1
            continue
        out.append(c)
        i += 1
    res = ''.join(out)
    # Capitalize words
    return ' '.join(w[:1].upper() + w[1:] for w in res.split())


def needs_llm(ntypes, dets, rebs):
    if set(ntypes) & LLM_TYPES:
        return True
    for d in dets:
        if EN_HINT_RE.search(d):
            return True
    if any('・' in r or 'ヴ' in r for r in rebs):
        return True
    return False


# --------------------------------------------------------------------------- XML parser

def parse_jmnedict(path):
    f_open = gzip.open if path.endswith('.gz') else open
    with f_open(path, 'rb') as f:
        head = []
        for _ in range(300):
            line = f.readline().decode('utf-8', errors='replace')
            head.append(line)
            if '<entry>' in line:
                break
    ents = dict(re.findall(r'<!ENTITY\s+([\w-]+)\s+"([^"]+)">', ''.join(head)))
    rev = {v: k for k, v in ents.items()}

    entries = []
    with f_open(path, 'rb') as f:
        for _, el in ET.iterparse(f, events=('end',)):
            if el.tag != 'entry':
                continue
            seq = int(el.findtext('ent_seq'))
            ks = [k.text for k in el.findall('.//keb') if k.text]
            rs = [r.text for r in el.findall('.//reb') if r.text]
            senses = []
            all_types = []
            all_dets = []
            for tr in el.findall('trans'):
                nt = [rev.get(x.text, x.text) for x in tr.findall('name_type') if x.text]
                dt = [x.text for x in tr.findall('trans_det') if x.text]
                all_types.extend(nt)
                all_dets.extend(dt)
                if dt:
                    senses.append({"t": nt, "d": dt})
            if senses and rs:
                entries.append({
                    "id": seq,
                    "k": ks,
                    "r": rs,
                    "types": list(dict.fromkeys(all_types)),
                    "senses": senses,
                    "llm": needs_llm(all_types, all_dets, rs),
                })
            el.clear()
    return entries


# --------------------------------------------------------------------------- LLM translation

SYSTEM_PROMPT = (
    "You are a Japanese-to-Russian translator for a Japanese proper-names dictionary (JMnedict).\n"
    "Translate each tab-separated line's English name/description into concise Russian.\n"
    "Input format:  ID\\tJP_WORD\\tTYPE\\tNAME_OR_DESC1 || NAME_OR_DESC2\n"
    "Output format: ID\\tRU1 || RU2\n"
    "Rules:\n"
    "1. Output ONLY lines in the exact format ID<TAB>RU1 || RU2, one entry per line.\n"
    "2. Keep the exact numeric ID and the same number of parts separated by \" || \".\n"
    "3. Use Russian Polivanov transliteration for Japanese names/places, and translate English words/notes into Russian.\n"
    "4. Write ONLY in Russian Cyrillic (no Chinese/Japanese characters, no mixed Cyrillic+Latin words)."
)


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
                if "id" in obj and obj.get("senses"):
                    cache[int(obj["id"])] = obj["senses"]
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
    headers = {"Content-Type": "application/json", "User-Agent": "jmnedict2yomitan/1.0"}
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


LINE_RE = re.compile(r'^\s*(\d+)\s*(?:\t|\s{2,})\s*(.+?)\s*$')


def parse_response(raw, expected_ids):
    raw = raw.strip()
    if raw.startswith("```"):
        raw = re.sub(r'^```[^\n]*\n|\n```$', '', raw).strip()
    good = {}
    for line in raw.splitlines():
        m = LINE_RE.match(line)
        if not m:
            continue
        seq = int(m.group(1))
        if seq not in expected_ids:
            continue
        parts = [p.strip() for p in m.group(2).split("||") if p.strip()]
        if not parts:
            continue
        if not any(CYR_RE.search(p) for p in parts):
            continue
        if any(CJK_RE.search(p) or MIXED_RE.search(p) for p in parts):
            continue
        good[seq] = parts
    return good


def translate_batch(batch, call_fn):
    expected = {e["id"] for e in batch}
    lines = []
    for e in batch:
        hw = "/".join(e["k"][:2]) if e["k"] else "/".join(e["r"][:2])
        rd = "/".join(e["r"][:2])
        w = f"{hw} [{rd}]" if e["k"] else rd
        tp = ",".join(e["types"][:3]) or "-"
        desc = " || ".join("; ".join(s["d"][:4]).replace("\t", " ") for s in e["senses"])
        lines.append(f"{e['id']}\t{w}\t{tp}\t{desc}")
    try:
        good = parse_response(call_fn("\n".join(lines)), expected)
    except Exception as ex:
        print(f"\n[warn] batch size={len(batch)} error: {ex}", file=sys.stderr)
        good = {}
    missing = [e for e in batch if e["id"] not in good]
    if missing and len(batch) > 1:
        if len(missing) == len(batch):
            mid = len(batch) // 2
            good.update(translate_batch(batch[:mid], call_fn))
            good.update(translate_batch(batch[mid:], call_fn))
        else:
            good.update(translate_batch(missing, call_fn))
    elif missing and len(batch) == 1:
        try:
            e = missing[0]
            hw = "/".join(e["k"][:2]) if e["k"] else "/".join(e["r"][:2])
            rd = "/".join(e["r"][:2])
            w = f"{hw} [{rd}]" if e["k"] else rd
            tp = ",".join(e["types"][:3]) or "-"
            desc = " || ".join("; ".join(s["d"][:4]).replace("\t", " ") for s in e["senses"])
            good.update(parse_response(call_fn(f"{e['id']}\t{w}\t{tp}\t{desc}"), expected))
        except Exception:
            pass
    return good


def make_pill(t):
    info = NAME_PILLS.get(t)
    if not info:
        return None
    label, title, color = info
    return {"tag": "span", "title": title, "data": {"code": label},
            "style": dict(S_PILL_BASE, backgroundColor=color), "content": label}


def main():
    ap = argparse.ArgumentParser(description="Convert JMnedict to Russian Yomitan dictionary")
    ap.add_argument("src", help="JMnedict.xml.gz")
    ap.add_argument("-o", "--out", default="jmnedict_ru.zip")
    ap.add_argument("--cache", default="jmnedict_ru_cache.jsonl")
    ap.add_argument("--url", default="https://openrouter.ai/api/v1")
    ap.add_argument("--api-key", default=os.environ.get("OPENAI_API_KEY", ""))
    ap.add_argument("--model", default="google/gemini-2.5-flash-lite")
    ap.add_argument("--workers", type=int, default=12)
    ap.add_argument("--batch-size", type=int, default=30)
    ap.add_argument("--dry-run", action="store_true", help="only print counts without translating or writing zip")
    a = ap.parse_args()

    print(f"parsing {a.src}...", file=sys.stderr)
    entries = parse_jmnedict(a.src)
    llm_entries = [e for e in entries if e["llm"]]
    cache = load_cache(a.cache)
    todo = [e for e in llm_entries if e["id"] not in cache]
    print(f"total={len(entries)}, polivanov_auto={len(entries) - len(llm_entries)}, "
          f"llm_needed={len(llm_entries)}, cached={len(cache)}, remaining={len(todo)}", file=sys.stderr)
    if a.dry_run:
        return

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
                    for e in b:
                        if e["id"] in res:
                            cache[e["id"]] = res[e["id"]]
                            out_f.write(json.dumps({"id": e["id"], "senses": res[e["id"]]}, ensure_ascii=False) + '\n')
                            done += 1
                    out_f.flush()
                    print(f"\rtranslated {done}/{len(todo)} ({time.time() - t0:.1f}s)   ",
                          end="", file=sys.stderr, flush=True)
            with concurrent.futures.ThreadPoolExecutor(max_workers=a.workers) as ex:
                list(ex.map(run_one, batches))
        print(file=sys.stderr)

    today = datetime.date.today().isoformat()
    index = {
        "title": "JMnedict-RU",
        "revision": f"jmnedict-ru-{today}",
        "format": 3,
        "sequenced": True,
        "author": "EDRDG JMnedict; converted by jmnedict2yomitan.py",
        "url": "https://www.edrdg.org/wiki/index.php/JMnedict",
        "description": "Словарь японских имён, фамилий, топонимов и названий (JMnedict) на русском языке.",
        "sourceLanguage": "ja",
        "targetLanguage": "ru",
    }

    n_rows = 0
    bank = []
    bank_no = 1
    with zipfile.ZipFile(a.out, 'w', zipfile.ZIP_DEFLATED) as z:
        z.writestr("index.json", json.dumps(index, ensure_ascii=False, indent=1))
        for e in entries:
            pills = [p for p in (make_pill(t) for t in e["types"]) if p]
            tr_senses = cache.get(e["id"])
            if not tr_senses:
                # Polivanov fallback for pure Japanese names/places (or skipped items)
                pol = " / ".join(dict.fromkeys(kana_to_polivanov(r) for r in e["r"]))
                tr_senses = [pol]
            lis = []
            for idx, txt in enumerate(tr_senses):
                s_pills = []
                if idx < len(e["senses"]):
                    s_pills = [p for p in (make_pill(t) for t in e["senses"][idx]["t"]) if p]
                nodes = list(s_pills)
                if s_pills:
                    nodes.append(" ")
                nodes.append(txt)
                lis.append({"tag": "li", "data": {"content": "sense"}, "style": {"marginBottom": "0.1em"},
                            "content": [{"tag": "div", "data": {"content": "gloss"}, "content": nodes}]})
            header = pills or [{"tag": "span", "style": S_PILL_BASE | {"backgroundColor": "#565656"}, "content": "имя"}]
            body = [{"tag": "div", "data": {"content": "header"}, "content": header},
                    {"tag": "ol", "style": {"marginTop": "0.1em", "marginBottom": "0.1em", "paddingLeft": "1.4em"},
                     "content": lis}]
            gloss = {"type": "structured-content", "content": body}
            pairs = [(k, r) for k in e["k"] for r in e["r"]] if e["k"] else [(r, r) for r in e["r"]]
            for term, rd in pairs:
                bank.append([term, rd if rd != term else "", "", "", 0, [gloss], e["id"], ""])
                n_rows += 1
                if len(bank) >= 10000:
                    z.writestr(f"term_bank_{bank_no}.json", json.dumps(bank, ensure_ascii=False, separators=(',', ':')))
                    bank_no += 1
                    bank = []
        if bank:
            z.writestr(f"term_bank_{bank_no}.json", json.dumps(bank, ensure_ascii=False, separators=(',', ':')))
    print(f"wrote {n_rows} terms -> {a.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
