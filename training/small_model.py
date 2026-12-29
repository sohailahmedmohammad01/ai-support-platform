"""Runs the trained small model. It needs only onnxruntime and tokenizers, not PyTorch."""
import json
from pathlib import Path

import numpy as np
import onnxruntime
from tokenizers import Tokenizer


class SmallModel:
    def __init__(self, folder: Path, threads: int = 2, file: str = "model.onnx"):
        options = onnxruntime.SessionOptions()
        options.intra_op_num_threads = threads  # The other services need the rest of the processor.
        self.session = onnxruntime.InferenceSession(str(folder / file), options, ["CPUExecutionProvider"])
        self.tokenizer = Tokenizer.from_file(str(folder / "tokenizer.json"))
        self.tokenizer.no_padding()
        self.tokenizer.enable_truncation(128)
        self.labels = json.loads((folder / "labels.json").read_text())

    def sort(self, text: str) -> tuple[str, float]:
        """The topic of a message, and how sure the model is, from 0 to 1."""
        words = self.tokenizer.encode(text)
        scores = self.session.run(None, {"input_ids": np.array([words.ids], np.int64),
                                         "attention_mask": np.array([words.attention_mask], np.int64)})[0][0]
        chances = np.exp(scores - scores.max())
        chances /= chances.sum()
        best = int(chances.argmax())
        return self.labels[best], float(chances[best])
