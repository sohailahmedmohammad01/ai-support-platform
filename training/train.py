"""Trains the small model that sorts messages, and saves it in a form that runs without PyTorch.

Run: training/.venv/bin/python training/train.py
The test messages are never used here, only in compare.py.
"""
import json
import random
import time
from collections import Counter
from pathlib import Path

import torch
from transformers import AutoModelForSequenceClassification, AutoTokenizer

HERE = Path(__file__).parent
BASE = "distilbert/distilbert-base-multilingual-cased"
REVISION = "45c032ab32cc946ad88a166f7cb282f58c753c2e"  # Always the same version of the base model.
OUT = HERE.parent / ".tools" / "small-model"
LABELS = ["order", "refund", "policy", "person", "other"]
MAX_TOKENS = 128
EPOCHS, BATCH, RATE = 6, 16, 4e-5


def split(rows: list[dict], share: float = 0.15) -> tuple[list[dict], list[dict]]:
    """Keeps all messages of one batch together, because they resemble each other."""
    kept = set()
    for label in LABELS:
        jobs = sorted({row["job"] for row in rows if row["label"] == label})
        random.Random(1).shuffle(jobs)
        kept.update(jobs[:max(1, round(len(jobs) * share))])
    return [r for r in rows if r["job"] not in kept], [r for r in rows if r["job"] in kept]


def main() -> None:
    torch.manual_seed(1)
    device = "mps" if torch.backends.mps.is_available() else "cpu"
    rows = [json.loads(line) for line in (HERE / "messages.jsonl").read_text().splitlines()]
    train, check = split(rows)
    print(len(train), "to learn from,", len(check), "to check with,", dict(Counter(r["label"] for r in train)))

    tokenizer = AutoTokenizer.from_pretrained(BASE, revision=REVISION)
    model = AutoModelForSequenceClassification.from_pretrained(
        BASE, revision=REVISION, num_labels=len(LABELS), id2label=dict(enumerate(LABELS)),
        label2id={label: i for i, label in enumerate(LABELS)}).to(device)

    def batch(part: list[dict]):
        words = tokenizer([r["text"] for r in part], padding=True, truncation=True, max_length=MAX_TOKENS,
                          return_tensors="pt").to(device)
        return words, torch.tensor([LABELS.index(r["label"]) for r in part], device=device)

    @torch.no_grad()
    def right(part: list[dict]) -> float:
        model.eval()
        hits = 0
        for start in range(0, len(part), 64):
            words, labels = batch(part[start:start + 64])
            hits += (model(**words).logits.argmax(-1) == labels).sum().item()
        return hits / len(part)

    steps = EPOCHS * -(-len(train) // BATCH)
    optimizer = torch.optim.AdamW(model.parameters(), lr=RATE, weight_decay=0.01)
    # A short warm-up, then ever smaller steps.
    schedule = torch.optim.lr_scheduler.LambdaLR(
        optimizer, lambda step: min((step + 1) / (0.1 * steps), (steps - step) / (0.9 * steps)))
    started, best, state = time.perf_counter(), -1.0, None
    for epoch in range(EPOCHS):
        model.train()
        random.Random(epoch).shuffle(train)
        for start in range(0, len(train), BATCH):
            words, labels = batch(train[start:start + BATCH])
            loss = torch.nn.functional.cross_entropy(model(**words).logits, labels)
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            schedule.step()
            optimizer.zero_grad()
        score = right(check)
        print(f"round {epoch + 1}: {score:.1%} right, {time.perf_counter() - started:.0f} s", flush=True)
        if score > best:
            best, state = score, {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}

    model.load_state_dict(state)
    save(model.cpu().eval(), tokenizer)


def save(model, tokenizer) -> None:
    """Saves the model as ONNX with 8-bit numbers: about a quarter of the size, and faster on a normal processor."""
    from onnxruntime.quantization import QuantType, quantize_dynamic

    class Logits(torch.nn.Module):
        def __init__(self):
            super().__init__()
            self.model = model

        def forward(self, input_ids, attention_mask):
            return self.model(input_ids=input_ids, attention_mask=attention_mask).logits

    OUT.mkdir(parents=True, exist_ok=True)
    words = tokenizer(["Where is my order?", "Hi"], padding=True, return_tensors="pt")
    size = {0: "batch", 1: "words"}
    torch.onnx.export(Logits(), (words["input_ids"], words["attention_mask"]), OUT / "full.onnx", dynamo=False,
                      input_names=["input_ids", "attention_mask"], output_names=["logits"], opset_version=17,
                      dynamic_axes={"input_ids": size, "attention_mask": size, "logits": {0: "batch"}})
    quantize_dynamic(OUT / "full.onnx", OUT / "model.onnx", weight_type=QuantType.QInt8)
    tokenizer.backend_tokenizer.save(str(OUT / "tokenizer.json"))
    (OUT / "labels.json").write_text(json.dumps(LABELS))
    for name in ("full", "model"):
        print(name, round((OUT / f"{name}.onnx").stat().st_size / 1e6), "MB")


if __name__ == "__main__":
    main()
