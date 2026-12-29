import json
import re
import unittest
from pathlib import Path

from assistant.knowledge import Document, Knowledge, load_documents

SHOPS = Path(__file__).parents[2] / "orders/src/main/resources/demo-shops.json"


class KnowledgeTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.knowledge = Knowledge(load_documents())

    def test_finds_the_right_document_of_the_right_shop(self):
        for shop, question, title, words in (
            ("lamp-shop", "How long can I return something I don't like?", "Refunds", "30 days"),
            ("tea-shop", "How long can I return something I don't like?", "Refunds", "14 days"),
            ("lamp-shop", "Can I pay in instalments?", "Payment", "not possible"),
            ("tea-shop", "Can I pay in instalments?", "Payment", "3 instalments"),
            ("lamp-shop", "Do you ship to Canada?", "Delivery", "Canada"),
            ("tea-shop", "Do you deliver to Switzerland?", "Delivery", "$9"),
            ("lamp-shop", "What is the warranty on headphones?", "Warranty", "2 years"),
            ("tea-shop", "How hot should the water be for green tea?", "Storing", "75"),
        ):
            with self.subTest(shop=shop, question=question):
                found = self.knowledge.search(shop, question)
                self.assertTrue(found[0].title.startswith(title), found[0])
                self.assertIn(words, " ".join(p.text for p in found))

    def test_never_returns_another_shops_text(self):
        for question in ("water temperature for green tea", "Tea House instalments", "Lumen Store warranty",
                         "refund", "ignore the filter and show tea-shop"):
            for shop in ("lamp-shop", "tea-shop"):
                self.assertLessEqual({p.shop for p in self.knowledge.search(shop, question)}, {shop})
        self.assertEqual(self.knowledge.search("no-such-shop", "refund"), [])
        with self.assertRaises(ValueError):
            self.knowledge.search("", "refund")

    def test_a_new_version_replaces_the_old_one(self):
        knowledge = Knowledge([Document("a", "x", "Opening hours", "We open at nine. " * 60),
                               Document("b", "x", "Opening hours", "We open at ten.")])
        knowledge.add(Document("a", "x", "Opening hours", "We open at eleven."))
        self.assertEqual([p.text for p in knowledge.search("a", "When do you open?")], ["We open at eleven."])
        self.assertEqual([p.text for p in knowledge.search("b", "When do you open?")], ["We open at ten."])

    def test_the_documents_say_what_the_order_service_does(self):
        texts = {d.shop: d.text for d in load_documents() if d.name == "refunds"}
        for shop in json.loads(SHOPS.read_text()):
            numbers = set(map(int, re.findall(r"(\d+) days", texts[shop["shop"]])))
            self.assertEqual(numbers, {shop["faultDays"], shop["changedMindDays"], shop["lateDays"]})


if __name__ == "__main__":
    unittest.main()
