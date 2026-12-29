"""Writes practice messages for training the small model, with the free local AI model.

Run: python3 training/generate.py   It continues where it stopped.
The test messages are not made here. They are written separately and never used for training.
"""
import itertools
import json
import os
import random
import re
import urllib.error
import urllib.request
from pathlib import Path

OUT = Path(__file__).parent / "messages.jsonl"
URL = os.getenv("OLLAMA_URL", "http://127.0.0.1:11434") + "/api/chat"
MODEL = os.getenv("LOCAL_MODEL", "qwen3:8b")

LABELS = {
    "order": "asks about their own order: where it is, when it arrives, what they bought, its status",
    "refund": "wants their money back or wants to return an item they already bought, and says why",
    "policy": "asks a general question about the shop's rules, such as how long returns are allowed, "
    "delivery costs, warranty or payment methods. It is not about one order of their own",
    "person": "wants to talk to a human, or makes a complaint about the service itself",
    "other": "writes something that has nothing to do with orders, refunds or shop rules, such as small "
    "talk, homework, coding, news or advice",
}
LANGUAGES = {"English": 2, "Hinglish (Hindi in Latin letters, mixed with English)": 1, "Spanish": 1, "German": 1}
STYLES = ["very short, like a text message", "angry or impatient", "with typing mistakes and no punctuation",
          "30 to 40 words long, with details that don't matter", "polite and indirect, without the obvious words"]
ITEMS = ["headphones", "a kettle", "running shoes", "a desk lamp", "tea", "a phone case", "a winter jacket",
         "a chair", "a toy", "a watch", "curtains", "a blender", "a book", "a backpack", "face cream"]
SHAPE = {"type": "object", "required": ["messages"], "properties": {
    "messages": {"type": "array", "minItems": 10, "maxItems": 10, "items": {"type": "string"}}}}


def ask(prompt: str, seed: int) -> list[str]:
    body = {"model": MODEL, "stream": False, "think": False, "format": SHAPE, "keep_alive": "10m",
            "messages": [{"role": "user", "content": prompt}],
            "options": {"temperature": 0.9, "seed": seed, "num_predict": 1200, "num_ctx": 8192}}
    request = urllib.request.Request(URL, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=300) as answer:
        return json.loads(json.load(answer)["message"]["content"])["messages"]


def main() -> None:
    jobs = [(label, language, style, turn) for label, (language, turns), style in
            itertools.product(LABELS, LANGUAGES.items(), STYLES) for turn in range(turns)]
    random.Random(7).shuffle(jobs)
    done, seen = set(), set()
    if OUT.exists():
        for line in OUT.read_text().splitlines():
            row = json.loads(line)
            done.add(row["job"])
            seen.add(re.sub(r"\W+", " ", row["text"].lower()).strip())
    with OUT.open("a") as out:
        for number, (label, language, style, turn) in enumerate(jobs):
            job = f"{label}|{language.split()[0]}|{STYLES.index(style)}|{turn}"
            if job in done:
                continue
            items = ", ".join(random.Random(number).sample(ITEMS, 5))
            try:
                messages = ask(
                    f"Write 10 different messages that customers send to an online shop's chat, in {language}. "
                    f"In every message the customer {LABELS[label]}. Style: {style}. "
                    f"If a product fits, use one of: {items}. Vary the first words and the length. "
                    "Write only the messages, without names or numbers in front.", number)
            except urllib.error.URLError as problem:
                raise SystemExit(f"The AI model can't be reached: {problem.reason}. Run this again to continue.")
            except (OSError, ValueError, KeyError) as problem:
                print("skipped", job, type(problem).__name__, flush=True)
                continue
            for text in messages:
                same = re.sub(r"\W+", " ", text.lower()).strip()
                if 2 < len(text) < 600 and same not in seen:
                    seen.add(same)
                    out.write(json.dumps({"job": job, "label": label, "language": language.split()[0],
                                          "text": text.strip()}, ensure_ascii=False) + "\n")
            out.flush()
            print(number + 1, "of", len(jobs), job, len(seen), flush=True)


if __name__ == "__main__":
    main()
