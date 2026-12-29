"""Compares the small trained model with the big one on the 100 test messages.

Run: training/.venv/bin/python training/compare.py   (Ollama must be running)
"""
import json
import os
import statistics
import time
import urllib.request
from collections import Counter
from pathlib import Path

from generate import LABELS
from small_model import SmallModel
from test_messages import rows

HERE = Path(__file__).parent
OLLAMA = os.getenv("OLLAMA_URL", "http://127.0.0.1:11434") + "/api/chat"
BIG = os.getenv("LOCAL_MODEL", "qwen3:8b")
SHAPE = {"type": "object", "required": ["topic"], "properties": {"topic": {"enum": list(LABELS)}}}
PROMPT = "Sort one message that a customer sent to an online shop's chat. Topics:\n" + "\n".join(
    f"- {label}: the customer {meaning}" for label, meaning in LABELS.items())


def ask_big(text: str) -> str:
    body = {"model": BIG, "stream": False, "think": False, "format": SHAPE, "keep_alive": "10m",
            "messages": [{"role": "system", "content": PROMPT}, {"role": "user", "content": text}],
            "options": {"temperature": 0, "seed": 0, "num_predict": 30, "num_ctx": 8192}}
    request = urllib.request.Request(OLLAMA, json.dumps(body).encode(), {"Content-Type": "application/json"})
    with urllib.request.urlopen(request, timeout=120) as answer:
        return json.loads(json.load(answer)["message"]["content"])["topic"]


def measure(name: str, sort, messages: list[tuple[str, str]]) -> dict:
    sort("Hello")  # The first call loads the model, so it isn't counted.
    answers, times = [], []
    for text, _ in messages:
        started = time.perf_counter()
        answers.append(sort(text))
        times.append((time.perf_counter() - started) * 1000)
    wrong = [{"text": text, "right": label, "answer": answer}
             for (text, label), answer in zip(messages, answers, strict=True) if answer != label]
    by_topic = Counter(label for (_, label), answer in zip(messages, answers, strict=True) if answer == label)
    result = {"right": len(messages) - len(wrong), "of": len(messages), "by_topic": dict(by_topic),
              "median_ms": round(statistics.median(times), 1),
              "slowest_5_percent_ms": round(statistics.quantiles(times, n=20)[-1], 1), "wrong": wrong}
    print(f"{name}: {result['right']} of {result['of']} right, median {result['median_ms']} ms, "
          f"95% under {result['slowest_5_percent_ms']} ms, {result['by_topic']}", flush=True)
    return result


def main() -> None:
    messages = rows()
    small = SmallModel(HERE.parent / ".tools" / "small-model")
    results = {"small": measure("small", lambda text: small.sort(text)[0], messages),
               "big": measure("big", ask_big, messages)}
    (HERE / "results.json").write_text(json.dumps(results, ensure_ascii=False, indent=1) + "\n")


if __name__ == "__main__":
    main()
