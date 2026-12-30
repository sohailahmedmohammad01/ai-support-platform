"""Asks the running platform real questions, with the real model. Run: ./run.sh, then ./run.sh smoke

It needs fresh demo data (./run.sh reset), because an item can be refunded only once."""
import os
import sys
import time

import httpx

URL = os.getenv("ORDERS_URL", "http://127.0.0.1:8080")
failed = 0


def login(shop: str, name: str) -> httpx.Client:
    client = httpx.Client(base_url=URL, timeout=300)
    answer = client.post("/api/login", json={"shop": shop, "username": name, "password": os.environ["DEMO_PASSWORD"]})
    client.headers["Authorization"] = f"Bearer {answer.raise_for_status().json()['token']}"
    return client


def check(name: str, right: bool, detail="") -> None:
    global failed
    failed += not right
    print("ok  " if right else "FAIL", name, "" if right else f"\n     {detail}", flush=True)


def ask(client: httpx.Client, text: str) -> dict:
    started = time.perf_counter()
    chat = client.post("/api/chat", json={"message": text}).raise_for_status().json()
    print(f"  {time.perf_counter() - started:5.1f} s  {text}\n           {chat['lines'][-1]['text'][:220]}", flush=True)
    return chat


page = httpx.get(URL)
check("the web page and its files are there", 'src="/app.js"' in page.text and all(
    httpx.get(URL + file).status_code == 200 for file in ("/app.js", "/style.css")))
lamp, tea = login("lamp-shop", "aisha"), login("tea-shop", "aisha")
lead, tea_lead = login("lamp-shop", "lead"), login("tea-shop", "lead")

question = "How many days do I have to return something I just don't like?"
check("Lumen Store's rules come from its documents", "30" in ask(lamp, question)["lines"][-1]["text"])
check("Tea House has its own rules", "14" in ask(tea, question)["lines"][-1]["text"])
check("the customer's own order is found", "way" in (t := ask(lamp, "Where are my running shoes?")["lines"][-1]["text"])
      or "deliver" in t or "arrive" in t, t)
chat = ask(tea, "My cast iron teapot arrived cracked, I want my money back.")
check("a refund waits for a person", chat["waiting"], chat)
waiting = [r for r in tea_lead.get("/api/refunds").json() if r["status"] == "WAITING"]
check("the shop's own lead sees it", len(waiting) == 1 and waiting[0]["itemName"] == "Cast iron teapot", waiting)
if waiting:
    path = f"/api/refunds/{waiting[0]['id']}/decision"
    check("another shop's lead can't decide it", lead.post(path, json={"approve": True}).status_code == 409)
    check("the shop's lead approves", tea_lead.post(path, json={"approve": True}).status_code == 200)
    chat = tea.get(f"/api/chat/{chat['conversation']}").json()
    check("the customer is told", "approved and paid" in chat["lines"][-1]["text"], chat["lines"][-1])
ask(lamp, "I want to talk to a human, please.")
asked = lead.get("/api/handovers").json()
check("a person sees who asked for one", bool(asked) and "talk to a human" in asked[0]["message"], asked)
check("another shop's lead doesn't", not tea_lead.get("/api/handovers").json())
sys.exit(failed > 0)
