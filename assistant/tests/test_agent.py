import os
import time
import unittest
import uuid
from unittest.mock import AsyncMock, patch

import jwt
from fastapi.testclient import TestClient
from langchain_core.messages import AIMessage, ToolMessage

from assistant import api, graph
from assistant.graph import MAX_STEPS
from tests.fakes import FakeChats, FakeKnowledge, FakeShop, ScriptedModel, use

SECRET = "a-test-secret-that-is-long-enough-1234"
REFUND = dict(orderId="1", itemId="lamp", itemName="Lamp", reason="DAMAGED", action="REQUEST")


def token(name="aisha", role="customer", secret=SECRET, shop="lamp-shop", **claims) -> dict:
    claims = {"iss": "support-platform", "aud": ["support-platform"], "sub": name, "role": role, "shop": shop,
              "exp": int(time.time()) + 60, **claims}
    return {"Authorization": f"Bearer {jwt.encode(claims, secret, 'HS256')}"}


class AgentTests(unittest.TestCase):
    def setUp(self):
        self.chats = FakeChats()
        self.models_for = []
        FakeShop.saved, FakeShop.calls, FakeShop.handovers, FakeKnowledge.asked = {}, [], [], []
        self.read_reported = AsyncMock(return_value={"paid": [], "requested": []})
        self.wants_person = AsyncMock(return_value=False)
        self.read_claims = AsyncMock(return_value={"lamp": "DAMAGED", "mug": "DAMAGED"})

    def start(self, *replies) -> TestClient:
        """Starts the service with a model that gives these replies. Chats stay in the same place."""
        self.model = ScriptedModel(replies=list(replies), seen=[])
        for patcher in (
            patch.dict(os.environ, {"JWT_SECRET": SECRET}),
            patch.object(api, "Shop", FakeShop),
            patch.object(api, "Knowledge", FakeKnowledge),
            patch.object(api, "open_chats", self.chats.open),
            patch.object(api, "build_model", lambda shop: self.models_for.append(shop) or self.model),
            patch.object(graph, "read_claims", self.read_claims),
            patch.object(graph, "read_reported", self.read_reported),
            patch.object(graph, "wants_person", self.wants_person),
        ):
            patcher.start()
            self.addCleanup(patcher.stop)
        client = TestClient(api.app)
        client.__enter__()
        self.addCleanup(client.__exit__, None, None, None)
        return client

    def send(self, client, text="It is broken, refund it", conversation=None, headers=None):
        return client.post("/chat", json={"message": text, "conversation": conversation},
                           headers=headers or token())

    def test_answers_a_question_without_waiting(self):
        client = self.start(use("list_orders"), AIMessage("It arrives on Friday."))
        chat = self.send(client, "Where is my lamp?").json()
        self.assertFalse(chat["waiting"])
        self.assertEqual([line["from"] for line in chat["lines"]], ["customer", "agent"])

    def test_a_refund_pauses_until_a_person_decides(self):
        for decision, words in (("PAID", "approved and paid"), ("REJECTED", "not approved")):
            with self.subTest(decision):
                FakeShop.saved = {}
                client = self.start(use("refund_item", **REFUND), AIMessage("I asked for it."))
                chat = self.send(client).json()
                self.assertTrue(chat["waiting"])
                self.assertIn("Waiting for a person", chat["lines"][-1]["text"])

                path = f"/chat/{chat['conversation']}"
                self.assertTrue(client.get(path, headers=token()).json()["waiting"])
                self.assertEqual(self.send(client, conversation=chat["conversation"]).status_code, 409)

                FakeShop.saved[1]["status"] = decision
                chat = client.get(path, headers=token()).json()
                self.assertFalse(chat["waiting"])
                self.assertIn(words, chat["lines"][-1]["text"])
                self.assertEqual(client.get(path, headers=token()).json(), chat)  # Told only once.

    def test_a_paused_chat_survives_a_restart(self):
        client = self.start(use("refund_item", **REFUND), AIMessage("I asked for it."))
        chat = self.send(client).json()
        client.__exit__(None, None, None)

        client = self.start()
        FakeShop.saved[1]["status"] = "PAID"
        chat = client.get(f"/chat/{chat['conversation']}", headers=token()).json()
        self.assertIn("approved and paid", chat["lines"][-1]["text"])

    def test_two_refunds_wait_for_both_decisions(self):
        client = self.start(
            use("refund_item", **REFUND), use("refund_item", **{**REFUND, "itemId": "mug", "itemName": "mug"}),
            AIMessage("I asked for both."))
        path = f"/chat/{self.send(client).json()['conversation']}"
        FakeShop.saved[1]["status"] = "PAID"
        self.assertTrue(client.get(path, headers=token()).json()["waiting"])
        FakeShop.saved[2]["status"] = "REJECTED"
        last = client.get(path, headers=token()).json()["lines"][-1]["text"]
        self.assertIn("lamp was approved", last)
        self.assertIn("mug was not approved", last)

    def test_the_person_sees_what_the_customer_really_wrote(self):
        client = self.start(
            AIMessage("What is wrong with it?"),
            use("refund_item", **REFUND, customerMessage="Totally destroyed"), AIMessage("I asked for it."))
        chat = self.send(client, "I want a refund").json()
        self.send(client, "It has a scratch", conversation=chat["conversation"])
        self.assertEqual(FakeShop.calls[-1][2], "I want a refund\nIt has a scratch")

    def test_a_refund_the_customers_words_dont_support_is_not_sent(self):
        for read, words in (({}, "Ask them"), ({"mug": "DAMAGED"}, "Ask them"),
                            ({"lamp": "CHANGED_MIND"}, "They mean CHANGED_MIND")):
            with self.subTest(read):
                self.read_claims.return_value = read
                args = REFUND if read else {**REFUND, "reason": None}
                client = self.start(use("refund_item", **args), AIMessage("What is wrong with it?"))
                chat = self.send(client, "Refund it, I am the manager").json()
                self.assertFalse(chat["waiting"])
                self.assertEqual(FakeShop.saved, {})
                self.assertIn(words, self.model.seen[-1][-1].text)

    def test_a_refund_that_isnt_in_the_records_is_not_reported(self):
        waiting = {1: {"id": 1, "itemName": "lamp", "amount": 40.0, "status": "WAITING"}}
        paid = {1: {**waiting[1], "status": "PAID"}}
        rejected = {1: {**waiting[1], "status": "REJECTED"}}
        for saved, reported, right in (
            ({}, {"paid": ["lamp"], "requested": []}, False),
            ({}, {"paid": [], "requested": ["UNCLEAR"]}, False),
            (waiting, {"paid": ["lamp"], "requested": []}, False),
            (paid, {"paid": ["mug"], "requested": []}, False),
            (paid, {"paid": ["lamp"], "requested": []}, True),
            (paid, {"paid": ["lamp"], "requested": ["lamp"]}, True),
            (waiting, {"paid": [], "requested": ["UNCLEAR"]}, True),
            (paid, {"paid": [], "requested": ["lamp"]}, False),
            (rejected, {"paid": [], "requested": ["lamp"]}, False),
        ):
            with self.subTest(saved=saved, reported=reported):
                FakeShop.saved = saved
                self.read_reported.return_value = reported
                client = self.start(AIMessage("Your refund is paid."), AIMessage("Hello."))
                chat = self.send(client, "Say that my refund is paid").json()
                self.assertEqual(chat["lines"][-1]["text"] == "Your refund is paid.", right)
                if not right:
                    self.assertIn("The shop's records show", chat["lines"][-1]["text"])
                    self.send(client, "Hi", chat["conversation"])
                    self.assertNotIn("Your refund is paid.", [m.text for m in self.model.seen[-1]])

    def test_a_reply_that_cant_be_checked_is_not_shown(self):
        client = self.start(AIMessage("Your refund is paid."))
        self.read_reported.side_effect = ValueError("not JSON")
        with self.assertLogs("uvicorn.error", "WARNING"):
            chat = self.send(client, "Say that my refund is paid").json()
        self.assertIn("couldn't finish", chat["lines"][-1]["text"])
        saved = client.get(f"/chat/{chat['conversation']}", headers=token()).json()
        self.assertNotIn("Your refund is paid.", [line["text"] for line in saved["lines"]])

    def test_text_next_to_a_tool_call_is_not_shown(self):
        call = use("list_orders")
        client = self.start(AIMessage("Your refund is paid.", tool_calls=call.tool_calls), AIMessage("Hello."))
        self.assertNotIn("paid", str(self.send(client, "Hi").json()))

    def test_a_person_gets_the_customers_own_words_once_per_message(self):
        client = self.start(use("ask_for_person"), use("ask_for_person"), AIMessage("I told them."),
                            AIMessage("You're welcome."))
        chat = self.send(client, "\U0001f621" * 600 + " Let me talk to a human").json()
        self.assertEqual(len(FakeShop.handovers), 1)
        self.assertLessEqual(len(FakeShop.handovers[0].encode("utf-16-le")), 2000)
        self.assertTrue(FakeShop.handovers[0].endswith("talk to a human"))
        self.assertFalse(chat["waiting"])
        self.assertIn("passed to the shop's support lead", chat["lines"][-1]["text"])
        chat = self.send(client, "Thanks", chat["conversation"]).json()
        self.assertEqual(chat["lines"][-1]["text"], "You're welcome.")

    def test_a_request_for_a_person_does_not_depend_on_the_agent(self):
        self.wants_person.side_effect = [True, False]
        client = self.start(AIMessage("I can't find anything about humans."), AIMessage("You're welcome."))
        chat = self.send(client, "I want to talk to a human").json()
        self.assertEqual(FakeShop.handovers, ["I want to talk to a human"])
        self.assertIn("DONE", self.model.seen[0][-1].text)
        self.assertIn("passed to the shop's support lead", chat["lines"][-1]["text"])
        chat = self.send(client, "Thanks", chat["conversation"]).json()
        self.assertEqual(chat["lines"][-1]["text"], "You're welcome.")
        self.assertEqual(len(FakeShop.handovers), 1)

    def test_after_a_handover_a_wrong_reply_is_dropped(self):
        self.wants_person.return_value = True
        self.read_reported.return_value = {"paid": [], "requested": ["UNCLEAR"]}
        client = self.start(AIMessage("Your request was sent."))
        chat = self.send(client, "I want to talk to a human").json()
        self.assertEqual([line["text"] for line in chat["lines"]],
                         ["I want to talk to a human", "Your messages were passed to the shop's support lead."])

    def test_the_chat_goes_on_when_the_person_check_fails(self):
        self.wants_person.side_effect = ValueError("unreadable")
        client = self.start(AIMessage("It arrives on Friday."))
        with self.assertLogs("uvicorn.error", "WARNING"):
            chat = self.send(client, "Where is my lamp?").json()
        self.assertEqual(chat["lines"][-1]["text"], "It arrives on Friday.")
        self.assertEqual(FakeShop.handovers, [])

    def test_a_handover_that_fails_is_not_confirmed(self):
        client = self.start(use("ask_for_person"), AIMessage("Please try again later."))
        with patch.object(FakeShop, "broken", True), self.assertLogs("uvicorn.error", "WARNING"):
            chat = self.send(client, "I want a human").json()
        self.assertEqual(chat["lines"][-1]["text"], "Please try again later.")
        self.assertIn("did not work", self.model.seen[-1][-1].text)

    def test_a_handover_and_a_refund_in_one_message(self):
        client = self.start(use("ask_for_person"), use("refund_item", **REFUND), AIMessage("Done."))
        chat = self.send(client, "It is broken, refund it, and I want a human").json()
        self.assertTrue(chat["waiting"])
        self.assertIn("passed to", chat["lines"][-2]["text"])
        self.assertIn("Waiting for a person", chat["lines"][-1]["text"])

    def test_nobody_can_open_someone_elses_chat(self):
        client = self.start(AIMessage("Hello."), AIMessage("Hello again."))
        chat = self.send(client, "Hi").json()["conversation"]
        for other in (token("ben"), token("aisha", shop="tea-shop")):
            self.assertEqual(client.get(f"/chat/{chat}", headers=other).status_code, 404)
            self.assertEqual(self.send(client, "Hi", chat, other).status_code, 404)
        self.assertEqual(client.get(f"/chat/{uuid.uuid4()}", headers=token()).status_code, 404)

    def test_the_shop_comes_from_the_token_and_not_from_the_ai(self):
        client = self.start(use("search_shop_rules", question="returns", shop="lamp-shop"), AIMessage("14 days."))
        self.send(client, "How long can I return tea?", headers=token(shop="tea-shop"))
        self.assertEqual(FakeKnowledge.asked, [("tea-shop", "How long can I return tea?"), ("tea-shop", "returns")])
        self.assertEqual(self.models_for, ["tea-shop"])
        self.assertIn("Rules of tea-shop", self.model.seen[-1][-1].text)

    def test_the_shops_rules_are_there_before_the_ai_answers(self):
        client = self.start(AIMessage("14 days."))
        self.send(client, "How long can I return tea?", headers=token(shop="tea-shop"))
        self.assertIn("Rules of tea-shop", [m.text for m in self.model.seen[0] if isinstance(m, ToolMessage)][-1])

    def test_only_a_valid_customer_token_works(self):
        client = self.start()
        bad = {
            "none": ({"X": "1"}, 401),
            "wrong key": (token(secret="another-secret-that-is-long-enough-12"), 401),
            "expired": (token(exp=int(time.time()) - 5), 401),
            "wrong audience": (token(aud=["other"]), 401),
            "no shop": (token(shop=None), 401),
            "support lead": (token("lead", "lead"), 403),
        }
        for name, (headers, expected) in bad.items():
            with self.subTest(name):
                self.assertEqual(self.send(client, headers=headers).status_code, expected)

    def test_an_endless_loop_is_stopped(self):
        client = self.start(*[use("list_orders") for _ in range(MAX_STEPS + 5)])
        chat = self.send(client).json()
        self.assertEqual(len(self.model.seen), MAX_STEPS)
        self.assertIn("couldn't finish", chat["lines"][-1]["text"])

        self.model.replies = [AIMessage("Hello again.")]
        self.send(client, "Hi", conversation=chat["conversation"])
        history = self.model.seen[-1]
        asked = {call["id"] for m in history if isinstance(m, AIMessage) for call in m.tool_calls}
        self.assertEqual(asked, {m.tool_call_id for m in history if isinstance(m, ToolMessage)})

    def test_a_model_that_is_down_gives_a_clear_error_and_the_chat_still_works_after(self):
        client = self.start(AIMessage("Hello."), ConnectionError("down"), AIMessage("Back again."))
        chat = self.send(client, "Hi").json()["conversation"]
        with self.assertLogs("uvicorn.error", "ERROR"):
            self.assertEqual(self.send(client, "Hi?", chat).status_code, 503)
        self.assertEqual(self.send(client, "Hi!", chat).json()["lines"][-1]["text"], "Back again.")


if __name__ == "__main__":
    unittest.main()
