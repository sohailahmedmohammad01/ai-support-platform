# AI Support Platform

A customer support platform for several online shops. An AI agent answers questions about orders and shop rules,
and prepares refunds. **The AI can only ask for a refund. Java code decides if the shop's policy allows it and how
much it is, and a person approves it before any (pretend) money moves.** Each shop has its own data, documents,
rules, AI budget and look.

Java 17 and Spring Boot for the services, Python with LangGraph and FastAPI for the agent, React and TypeScript for
the page, PostgreSQL, Redis, Kafka and Qdrant. It runs on one computer with a free local model (Qwen3 8B) and no API
key. The shops, orders and money are made up.

**What it shows:**
- With Kafka stopped, a refund was still approved within 0.02 seconds. Both waiting events arrived 3 seconds after
  Kafka was running again.
- Two copies of the gateway, asked at the same moment, never spend more than a shop's daily AI budget.
- PostgreSQL itself keeps each shop's orders, refunds and events apart, even if a query forgets to.
- 121 automatic tests. The Java ones run against real PostgreSQL, Redis and Kafka.

[Watch the 85-second demo](https://sohailahmedmohammad01.github.io/Portfolio/videos/ai-support-platform-demo.mp4)

## Start it

You need macOS or Linux, Docker, Java 17 and Python 3. On Linux, also install [Ollama](https://ollama.com). It was
built and tested on a Mac with 16 GB of memory. It hasn't been tried on Linux yet.

```bash
./run.sh
```

The first start downloads about 6 to 7 GB, mostly the AI model. Then open http://localhost:8080. The password is
`DEMO_PASSWORD` in the `.env` file that `run.sh` creates. The first answer can take up to a minute, because the model
has to load.

1. Choose **Tea House**, sign in as **Aisha** and write: `My cast iron teapot arrived cracked, I want my money back.`
2. In a private window, choose **Tea House** again, sign in as **Support lead**, and click **Approve and pay**.
3. Aisha's chat shows the decision.

To see that no event is lost, stop Kafka before step 2 with `docker compose stop kafka`. The approval still works.
After `docker compose start kafka`, the events arrive. This prints the audit trail:

```bash
PASSWORD=$(grep ^DEMO_PASSWORD= .env | cut -d= -f2)
TOKEN=$(curl -s localhost:8080/api/login -H 'Content-Type: application/json' \
  -d "{\"shop\":\"tea-shop\",\"username\":\"lead\",\"password\":\"$PASSWORD\"}" \
  | python3 -c 'import json,sys; print(json.load(sys.stdin)["token"])')
curl -s localhost:8102/api/audit -H "Authorization: Bearer $TOKEN" | python3 -m json.tool
```

| Command | What it does |
|---|---|
| `./run.sh test` | All tests. They need Docker, but not the AI model |
| `./run.sh smoke` | Asks the running platform real questions, with the real model. Needs fresh demo data |
| `./run.sh page` | For work on the page: shows changes at once on http://localhost:5173. Needs the running platform |
| `./run.sh reset` | Clears the demo data. Stop the platform first |
| `docker compose stop` | Stops the databases, which keep running after Ctrl+C |

## How it works

```mermaid
flowchart LR
  U[Customer or support lead] --> W[Web page, React]
  W --> O[Order service, Java]
  O -->|message and token| A[Agent, Python]
  A -->|MCP tools and token| O
  A --> G[LLM gateway, Java]
  G --> M[AI model]
  A --> Q[(Qdrant: shop documents)]
  G --> R[(Redis: limits, budgets, cache)]
  O --> P[(PostgreSQL)]
  O -->|refund events| K[[Kafka]]
  K --> T[Audit service, Java]
  T --> P
```

| Part | What it does |
|---|---|
| [`gateway`](gateway) | The only way to the AI model. Checks each shop's key, pace and budget, and records what every request cost |
| [`orders`](orders) | Orders, refund rules and approvals. Hands out the web page, and offers its tools to the agent over MCP |
| [`web`](web) | The page for customers and support leads, in React and TypeScript |
| [`assistant`](assistant) | The agent, the document search and the saved chats |
| [`audit`](audit) | Reads refund events from Kafka and keeps a history that it can't change |
| [`simulator`](simulator) | A pretend AI provider that tests can slow down or break |
| [`training`](training) | Not finished: a small model that sorts messages |

What happens to one message:

1. The agent looks up the customer's orders and searches the shop's documents before the AI writes anything. Small
   models often forget to look and then make something up.
2. A separate short question decides if the customer wants a person. If so, code passes the chat on.
3. The AI answers or calls a tool. A refund request is sent only if a second check agrees that the customer's own
   words support the item and the reason.
4. If the reply says something about a refund, it is compared with the database. If they differ, the customer sees
   the records instead.
5. If a refund is waiting, the chat pauses and is saved in PostgreSQL. It continues after a person decides, even
   after a restart.

## Decisions worth explaining

### Refund events are never lost
Saving a refund and sending a Kafka message are two systems, so one could succeed without the other. The refund and
its event are therefore saved in one database transaction, in an [outbox table](orders/src/main/resources/db/migration/V2__outbox.sql).
A [relay](orders/src/main/java/dev/supportplatform/orders/OutboxRelay.java) sends waiting events and marks them only
after Kafka confirms.

- An event can arrive twice, so the audit service ignores an event id it already has.
- All events of one refund have the same key, so they stay in order.
- A broken event goes to its own topic, so it doesn't block the ones behind it. If only the database is down, the
  service waits and tries again.

### The database keeps shops apart
Orders, refunds, events and the audit trail use PostgreSQL row-level security: a query sees only the rows of the shop
it works for. The shop comes from the signed token, never from the AI. The order and audit services also give up the
owner's rights when they connect. The order service can't delete anything or change an amount, and the relay can read
nothing but the outbox.

### A budget that two servers can't overspend
Checking a budget and then spending it leaves a gap where two servers both see room for the last request. A
[Redis script](gateway/src/main/resources/scripts/admit.lua) checks the pace and the budget and sets aside the most
the request can cost, in one step. What wasn't used is given back afterwards. If Redis is down, the answer is no,
because nobody knows what the shop has spent.

The gateway also stops asking a provider that keeps failing, moves to the next one, and never mixes two providers in
one answer.

### A small model shouldn't decide alone
The agent has a tool for passing a chat to a person. With the real model it missed 6 of 6 requests such as "I want to
talk to a human", and better instructions didn't help. Now a [separate question](assistant/assistant/wants.py)
decides, and code does the rest. It sorted 54 of 54 test messages correctly. Only the last 10 were written after its
final change, so this is an early result and not a benchmark.

## Tests

| | Tests | They cover |
|---|---|---|
| Java | 78 | Refund rules, shops kept apart, 1 payment when approvals arrive together, budgets, provider failures, Kafka and database outages |
| Page | 16 | Signing in and out, waiting for a decision, late and failed answers, two leads deciding at once |
| Python | 27 | The agent's steps, wrong replies, passing on a chat, saved chats, document search |

The Java tests start real PostgreSQL, Redis and Kafka in Docker. The AI model is replaced in the automatic tests, so
they check the code around the AI and not how good its answers are.

## What it can't do yet

- **How often the AI answers correctly hasn't been measured here.** An earlier version of the agent was, with every
  failure listed: [order-support-agent](https://github.com/sohailahmedmohammad01/order-support-agent#results).
- **It is slow on a laptop.** In a test run on the Mac, five answers took 12 to 35 seconds each. There are no load
  test results yet.
- **Real chats have no second AI provider.** Switching providers is built and tested, but only with the simulated one.
- **It isn't ready for real customers.** The demo uses one shared password, one Kafka server and no encryption
  between services.

Next: Kubernetes, monitoring, quality and load tests, and the small model.
