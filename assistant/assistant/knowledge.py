"""Search in a shop's own documents: meaning and keywords together, then a second, closer look."""
import os
import threading
import uuid
from contextlib import nullcontext
from dataclasses import dataclass
from pathlib import Path

from fastembed import SparseTextEmbedding, TextEmbedding
from fastembed.rerank.cross_encoder import TextCrossEncoder
from qdrant_client import QdrantClient, models

from assistant.chunking import chunk_text

FOLDER = Path(__file__).parent.parent / "knowledge"
COLLECTION = "knowledge"
CANDIDATES = 20
# Below this score a passage doesn't fit the question. Measured in the role-aware-rag project.
MIN_SCORE = -8.0


@dataclass(frozen=True)
class Document:
    shop: str
    name: str
    title: str
    text: str


@dataclass(frozen=True)
class Passage:
    shop: str
    title: str
    text: str
    score: float


def load_documents(folder: Path = FOLDER) -> list[Document]:
    """Each folder belongs to one shop. The first line of a document is its title."""
    documents = []
    for path in sorted(folder.glob("*/*.md")):
        title, _, text = path.read_text(encoding="utf-8").partition("\n")
        documents.append(Document(path.parent.name, path.stem, title.lstrip("# ").strip(), text.strip()))
    return documents


class Knowledge:
    def __init__(self, documents: list[Document], url: str = "") -> None:
        cache = os.getenv("MODEL_CACHE") or None
        self._dense = TextEmbedding("BAAI/bge-small-en-v1.5", cache_dir=cache)
        self._keywords = SparseTextEmbedding("Qdrant/bm25", cache_dir=cache)
        self._reranker = TextCrossEncoder("Xenova/ms-marco-MiniLM-L-6-v2", cache_dir=cache)
        self._client = QdrantClient(url=url) if url else QdrantClient(":memory:")
        # Qdrant inside this process can't handle two calls at once. A Qdrant server can.
        self._lock = nullcontext() if url else threading.Lock()
        if not self._client.collection_exists(COLLECTION):
            self._client.create_collection(
                COLLECTION,
                vectors_config={"dense": models.VectorParams(size=384, distance=models.Distance.COSINE)},
                sparse_vectors_config={"bm25": models.SparseVectorParams(modifier=models.Modifier.IDF)},
            )
            if url:
                # Tells Qdrant to keep each shop's vectors together, so its searches stay fast.
                self._client.create_payload_index(COLLECTION, "shop", models.KeywordIndexParams(
                    type=models.KeywordIndexType.KEYWORD, is_tenant=True))
        for document in documents:
            self.add(document)

    def add(self, document: Document) -> None:
        """Adds a document, or replaces its earlier version."""
        texts = chunk_text(document.text)
        titled = [f"{document.title}\n{text}" for text in texts]
        points = [
            models.PointStruct(
                id=str(uuid.uuid5(uuid.NAMESPACE_URL, f"{document.shop}/{document.name}#{number}")),
                vector={"dense": dense.tolist(), "bm25": models.SparseVector(**words.as_object())},
                payload={"shop": document.shop, "name": document.name, "title": document.title, "text": text},
            )
            for number, (text, dense, words) in enumerate(
                zip(texts, self._dense.embed(titled), self._keywords.embed(titled), strict=True))
        ]
        earlier = models.Filter(must=[
            models.FieldCondition(key="shop", match=models.MatchValue(value=document.shop)),
            models.FieldCondition(key="name", match=models.MatchValue(value=document.name)),
        ])
        with self._lock:
            self._client.delete(COLLECTION, models.FilterSelector(filter=earlier), wait=True)
            self._client.upsert(COLLECTION, points, wait=True)

    def search(self, shop: str, question: str, limit: int = 3) -> list[Passage]:
        if not shop:
            raise ValueError("shop is required")
        # The filter is inside both searches, so another shop's text is never even fetched.
        own = models.Filter(must=[models.FieldCondition(key="shop", match=models.MatchValue(value=shop))])
        dense = next(iter(self._dense.query_embed(question))).tolist()
        words = models.SparseVector(**next(iter(self._keywords.query_embed(question))).as_object())
        with self._lock:
            points = self._client.query_points(
                COLLECTION,
                prefetch=[models.Prefetch(query=dense, using="dense", filter=own, limit=CANDIDATES),
                          models.Prefetch(query=words, using="bm25", filter=own, limit=CANDIDATES)],
                query=models.FusionQuery(fusion=models.Fusion.RRF),
                query_filter=own,
                limit=CANDIDATES,
            ).points
        if not points:
            return []
        scores = self._reranker.rerank(question, [f"{p.payload['title']}\n{p.payload['text']}" for p in points])
        found = [Passage(p.payload["shop"], p.payload["title"], p.payload["text"], score)
                 for p, score in zip(points, scores, strict=True) if score >= MIN_SCORE]
        return sorted(found, key=lambda p: p.score, reverse=True)[:limit]
