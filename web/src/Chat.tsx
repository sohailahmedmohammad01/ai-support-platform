import { type FormEvent, type RefObject, useEffect, useRef, useState } from 'react';
import type { Api, Conversation } from './api';
import { useServerData } from './useServerData';

const NO_ANSWER = 'The assistant did not answer. Check that the assistant and the model are running, then try again.';

export function Chat({ api, ideas, draft, onDraft, input, onNew, onAnswer, onWorking }: {
  api: Api;
  ideas: string[];
  draft: string;
  onDraft: (text: string) => void;
  input: RefObject<HTMLInputElement | null>;
  onNew: () => void;
  onAnswer: () => void;
  onWorking: (working: boolean) => void;
}) {
  const [chat, setChat] = useState<Conversation | null>(null);
  const [sending, setSending] = useState<string | null>(null);
  const [problem, setProblem] = useState('');
  const request = useRef<AbortController | null>(null);
  const scroll = useRef<HTMLDivElement>(null);
  const waiting = chat?.waiting ?? false;
  const closed = waiting || sending !== null;

  // A closed chat must not change the page any more.
  useEffect(() => () => request.current?.abort(), []);

  useEffect(() => {
    if (!closed) input.current?.focus({ preventScroll: true });
  }, [closed, input]);

  useEffect(() => {
    if (scroll.current) scroll.current.scrollTop = scroll.current.scrollHeight;
  }, [chat, sending]);

  async function ask(text: string) {
    if (closed) return;
    const { signal } = (request.current = new AbortController());
    setProblem('');
    setSending(text);
    onWorking(true);
    try {
      setChat(await api.send(chat?.conversation ?? null, text, signal));
      onDraft('');
      onAnswer();
    } catch {
      if (signal.aborted) return;
      onDraft(text); // So the customer doesn't have to write it again.
      setProblem(NO_ANSWER);
    }
    setSending(null);
    onWorking(false);
  }

  function submit(event: FormEvent) {
    event.preventDefault();
    if (draft.trim()) void ask(draft.trim());
  }

  function decided(answer: Conversation) {
    setChat(answer);
    onAnswer();
  }

  const lines = chat?.lines ?? [];
  return (
    <section className="panel" aria-labelledby="chat-title">
      <div className="panel-head">
        <h2 id="chat-title">Ask the assistant</h2>
        <button type="button" className="quiet" onClick={onNew}>New chat</button>
      </div>
      <div className="scroll" ref={scroll}>
        {!chat && sending === null && (
          <div className="welcome">
            <p>I can find your orders, explain the shop's rules and prepare a refund. A person approves every refund.</p>
            <div className="ideas">
              {ideas.map((idea) => (
                <button key={idea} type="button" className="quiet" onClick={() => ask(idea)}>{idea}</button>
              ))}
            </div>
          </div>
        )}
        <ol className="chat" aria-live="polite">
          {lines.map((line, i) => {
            const open = waiting && i === lines.length - 1; // The refund that still waits for a person.
            // Lines are only ever added at the end, so their position is a safe key.
            return <li key={i} className={line.from === 'status' && !open ? 'status done' : line.from}>{line.text}</li>;
          })}
          {sending !== null && <li className="customer">{sending}</li>}
          {sending !== null && <li className="busy">Looking up your orders and the shop’s rules…</li>}
        </ol>
      </div>
      <p className="chat-problem" role="alert">{problem}</p>
      <form className="send" onSubmit={submit}>
        <input ref={input} value={draft} onChange={(event) => onDraft(event.target.value)} disabled={closed}
          maxLength={1000} required autoComplete="off" aria-label="Your message"
          placeholder={waiting ? 'You can write again after the decision' : 'Write a message'} />
        <button disabled={closed}>Send</button>
      </form>
      {chat && waiting && <WaitForDecision api={api} conversation={chat.conversation} onDecided={decided} />}
    </section>
  );
}

/** Shows nothing. It asks every few seconds whether the support lead has decided. */
function WaitForDecision({ api, conversation, onDecided }: {
  api: Api; conversation: string; onDecided: (answer: Conversation) => void;
}) {
  useServerData(async (signal) => {
    const answer = await api.chat(conversation, signal);
    if (!answer.waiting && !signal.aborted) onDecided(answer);
  }, 4000);
  return null;
}
