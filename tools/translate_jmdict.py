#!/usr/bin/env python3
"""
translate_jmdict.py — batch-translate JMdict entries (from missing_jmdict.jsonl or all_jmdict.jsonl)
into Russian using a local Ollama model or any OpenAI-compatible cloud API
(OpenRouter, Google Gemini OpenAI endpoint, DeepSeek, OpenAI), with compact TSV prompts,
parallel workers, rate-limit retries, incremental JSONL caching, and automatic batch splitting.

Usage (local Ollama):
    python translate_jmdict.py missing_jmdict.jsonl -o jmdict_ru_cache.jsonl --skip-names

Usage (cloud API, e.g. OpenRouter / Gemini / DeepSeek):
    python translate_jmdict.py missing_jmdict.jsonl -o jmdict_ru_cache.jsonl --backend openai --url https://openrouter.ai/api/v1 --api-key "sk-..." --model google/gemini-2.5-flash --workers 12 --batch-size 30 --skip-names
"""
import argparse
import concurrent.futures
import json
import os
import re
import sys
import threading
import time
import urllib.error
import urllib.request

CYR_RE = re.compile(r'[А-Яа-яЁё]')
CJK_RE = re.compile(r'[\u3040-\u30ff\u3400-\u9fff\uf900-\ufaff]')
MIXED_RE = re.compile(r'[А-Яа-яЁё][A-Za-z]|[A-Za-z][А-Яа-яЁё]')
NAME_TAGS = {"organization", "company", "work", "product", "person", "place", "station", "serv"}

SYSTEM_PROMPT = (
    "You are a Japanese-to-Russian lexicographer. "
    "Translate each tab-separated line from English to concise, natural, grammatically correct Russian dictionary glosses.\n"
    "Input format:  ID\\tWORD\\tPOS\\tSENSE1 || SENSE2\n"
    "Output format: ID\\tRU_SENSE1 || RU_SENSE2\n"
    "Rules:\n"
    "1. Output ONLY translated lines in the exact format ID<TAB>RU_SENSE1 || RU_SENSE2, one entry per line.\n"
    "2. Keep the exact numeric ID and the exact same number of senses separated by \" || \".\n"
    "3. Within a sense, separate Russian synonyms with \"; \" (no numbering, no explanations).\n"
    "4. Write ONLY in Russian Cyrillic (never output Chinese/Japanese characters, never mix Latin and Cyrillic in one word, translate all English words into Russian except standard abbreviations like CD, DVD, USB, IT).\n"
    "5. Use WORD and POS to pick the right Russian meaning and part of speech."
)


def load_done_ids(cache_path):
    done = set()
    if not os.path.exists(cache_path):
        return done
    with open(cache_path, 'r', encoding='utf-8') as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
                if "id" in obj and obj.get("senses"):
                    done.add(int(obj["id"]))
            except Exception:
                pass
    return done


def format_batch(batch):
    lines = []
    for rec in batch:
        hw = "/".join(rec["k"][:2]) if rec["k"] else "/".join(rec["r"][:2])
        rd = "/".join(rec["r"][:2])
        w = f"{hw} [{rd}]" if rec["k"] else rd
        pos = ",".join(rec["pos"][:4]) or "-"
        senses = " || ".join("; ".join(s["g"][:5]).replace("\t", " ") for s in rec["senses"])
        lines.append(f"{rec['id']}\t{w}\t{pos}\t{senses}")
    return "\n".join(lines)


def call_ollama(url, model, user_msg, num_ctx=4096, timeout=180):
    payload = {
        "model": model,
        "messages": [
            {"role": "system", "content": SYSTEM_PROMPT},
            {"role": "user", "content": user_msg},
        ],
        "stream": False,
        "options": {"temperature": 0.1, "num_ctx": num_ctx},
    }
    req = urllib.request.Request(
        url.rstrip('/') + "/api/chat",
        data=json.dumps(payload).encode('utf-8'),
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        data = json.loads(resp.read().decode('utf-8'))
    return data["message"]["content"]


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
    headers = {"Content-Type": "application/json", "User-Agent": "warodai2yomitan/1.0"}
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
            err_body = e.read().decode('utf-8', errors='replace')[:300]
            raise RuntimeError(f"HTTP {e.code}: {err_body}") from e
        except Exception:
            if attempt + 1 < max_retries:
                time.sleep(1.5 * (2 ** attempt))
                continue
            raise


LINE_RE = re.compile(r'^\s*(\d+)\s*(?:\t|\s{2,})\s*(.+?)\s*$')


def parse_response(raw, expected_map):
    raw = raw.strip()
    if raw.startswith("```"):
        raw = re.sub(r'^```[^\n]*\n|\n```$', '', raw).strip()
    good = {}
    for line in raw.splitlines():
        m = LINE_RE.match(line)
        if not m:
            continue
        seq = int(m.group(1))
        if seq not in expected_map:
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
    expected = {r["id"]: r for r in batch}
    msg = format_batch(batch)
    try:
        raw = call_fn(msg)
        good = parse_response(raw, expected)
    except Exception as ex:
        print(f"\n[warn] batch size={len(batch)} error: {ex}", file=sys.stderr)
        good = {}

    missing = [r for r in batch if r["id"] not in good]
    if missing and len(batch) > 1:
        if len(missing) == len(batch):
            mid = len(batch) // 2
            good.update(translate_batch(batch[:mid], call_fn))
            good.update(translate_batch(batch[mid:], call_fn))
        else:
            good.update(translate_batch(missing, call_fn))
    elif missing and len(batch) == 1:
        try:
            raw = call_fn(format_batch(missing))
            good.update(parse_response(raw, expected))
        except Exception:
            pass
    return good


def main():
    ap = argparse.ArgumentParser(description="Translate JMdict entries to Russian via Ollama or OpenAI-compatible API")
    ap.add_argument("src", help="missing_jmdict.jsonl or all_jmdict.jsonl")
    ap.add_argument("-o", "--out", default="jmdict_ru_cache.jsonl", help="output JSONL cache")
    ap.add_argument("--backend", choices=["ollama", "openai"], default="ollama")
    ap.add_argument("--url", default=None, help="API base URL (default: http://localhost:11434 for ollama)")
    ap.add_argument("--api-key", default=os.environ.get("OPENAI_API_KEY", ""))
    ap.add_argument("--model", default="gemma3:12b")
    ap.add_argument("--batch-size", type=int, default=20)
    ap.add_argument("--workers", type=int, default=1, help="parallel request threads (use 10-15 for cloud APIs)")
    ap.add_argument("--num-ctx", type=int, default=4096)
    ap.add_argument("--skip-names", action="store_true",
                    help="skip proper names, companies, organizations, works, products")
    ap.add_argument("--limit", type=int, default=0, help="translate at most N entries (0 = all)")
    a = ap.parse_args()

    url = a.url or ("http://localhost:11434" if a.backend == "ollama" else "https://api.openai.com/v1")
    if a.backend == "ollama":
        call_fn = lambda msg: call_ollama(url, a.model, msg, num_ctx=a.num_ctx)
    else:
        call_fn = lambda msg: call_openai(url, a.api_key, a.model, msg)

    done = load_done_ids(a.out)
    todo = []
    skipped_names = 0
    with open(a.src, 'r', encoding='utf-8') as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            rec = json.loads(line)
            if a.skip_names and (set(rec.get("misc", [])) & NAME_TAGS):
                skipped_names += 1
                continue
            if rec["id"] not in done:
                todo.append(rec)
                if a.limit and len(todo) >= a.limit:
                    break

    print(f"cached={len(done)}, skipped_names={skipped_names}, remaining={len(todo)}, workers={a.workers}", file=sys.stderr)
    if not todo:
        return

    batches = [todo[i:i + a.batch_size] for i in range(0, len(todo), a.batch_size)]
    t0 = time.time()
    translated = 0
    processed = 0
    lock = threading.Lock()

    with open(a.out, 'a', encoding='utf-8') as out_f:
        def process_one(batch):
            nonlocal translated, processed
            res = translate_batch(batch, call_fn)
            with lock:
                for r in batch:
                    seq = r["id"]
                    if seq in res:
                        out_f.write(json.dumps({"id": seq, "senses": res[seq]}, ensure_ascii=False) + '\n')
                        translated += 1
                out_f.flush()
                processed += len(batch)
                dt = max(0.1, time.time() - t0)
                rate = translated / dt
                eta_m = (len(todo) - processed) / max(rate, 0.01) / 60
                print(f"\r{processed}/{len(todo)} (ok={translated}, {rate:.2f} entries/s, ETA ~{eta_m:.1f}m)   ",
                      end="", file=sys.stderr, flush=True)

        if a.workers <= 1:
            for b in batches:
                process_one(b)
        else:
            with concurrent.futures.ThreadPoolExecutor(max_workers=a.workers) as ex:
                list(ex.map(process_one, batches))

    print(f"\ndone: translated {translated} entries in {time.time() - t0:.1f}s -> {a.out}", file=sys.stderr)


if __name__ == "__main__":
    main()
