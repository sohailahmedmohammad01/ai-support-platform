import asyncio
import os
import unittest
import uuid
from unittest.mock import patch

from langchain_core.messages import HumanMessage
from langgraph.graph import END, START, MessagesState, StateGraph

from assistant import chats


@unittest.skipUnless(os.getenv("CHATS_DB"), "needs PostgreSQL, see run.sh")
class ChatsTests(unittest.IsolatedAsyncioTestCase):
    async def test_another_copy_continues_a_saved_chat(self):
        flow = StateGraph(MessagesState)
        flow.add_node("stay", lambda state: {})
        flow.add_edge(START, "stay")
        flow.add_edge("stay", END)
        config = {"configurable": {"thread_id": f"test/{uuid.uuid4()}"}}
        async with chats.open_chats() as one, chats.open_chats() as two:
            await flow.compile(checkpointer=one.saver).ainvoke({"messages": [HumanMessage("Hello")]}, config)
            state = await flow.compile(checkpointer=two.saver).aget_state(config)
            self.assertEqual(state.values["messages"][0].text, "Hello")

    async def test_two_copies_take_turns_on_one_chat_but_not_on_different_ones(self):
        key, order = f"test/{uuid.uuid4()}", []

        async def work(copy, name, chat):
            async with copy.only_one(chat):
                order.append(f"{name} starts")
                await asyncio.sleep(0.4)
                order.append(f"{name} ends")

        async with chats.open_chats() as one, chats.open_chats() as two:
            await asyncio.gather(work(one, "a", key), work(two, "b", key))
            self.assertEqual([line.split()[1] for line in order], ["starts", "ends", "starts", "ends"])
            order.clear()
            await asyncio.gather(work(one, "a", key), work(two, "b", key + "-other"))
            self.assertEqual([line.split()[1] for line in order], ["starts", "starts", "ends", "ends"])
            with patch.object(chats, "PATIENCE", 0.25):
                async with one.only_one(key):
                    with self.assertRaises(chats.Busy):
                        async with two.only_one(key):
                            pass


if __name__ == "__main__":
    unittest.main()
