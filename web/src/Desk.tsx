import { type ReactNode, useState } from 'react';
import { type Activity, type Api, ApiError, type Refund } from './api';
import { capital, minute, money } from './shops';
import { useServerData } from './useServerData';

const REASON = { DAMAGED: 'damaged', WRONG_ITEM: 'wrong item', NOT_ARRIVED: 'not arrived', CHANGED_MIND: 'changed mind' };
const total = (refunds: Refund[]) => money(refunds.reduce((sum, refund) => sum + refund.amount, 0));

export function Desk({ api }: { api: Api }) {
  const { data, failed, refresh } = useServerData(async (signal) => {
    const [refunds, activity, handovers] = await Promise.all(
      [api.refunds(signal), api.activity(signal), api.handovers(signal)]);
    return { refunds, activity, handovers };
  }, 4000);
  const [problem, setProblem] = useState('');

  async function decide(refund: Refund, approve: boolean) {
    setProblem('');
    try {
      await api.decide(refund.id, approve);
    } catch (error) {
      const taken = error instanceof ApiError && error.status === 409;
      setProblem(taken ? 'Someone already decided this refund.' : 'The decision was not saved. Try again.');
      if (!taken) throw error;
    } finally {
      refresh();
    }
  }

  const refunds = data?.refunds ?? [];
  const waiting = refunds.filter((refund) => refund.status === 'WAITING');
  const decided = refunds.filter((refund) => refund.status !== 'WAITING');
  return (
    <>
      <p className="message" role="status">{problem || (failed ? 'The list could not be loaded.' : '')}</p>
      {data && (
        <>
          <dl className="numbers">
            <div><dt>Waiting for you</dt><dd>{waiting.length}</dd></div>
            <div><dt>Amount waiting</dt><dd>{total(waiting)}</dd></div>
            <div><dt>Paid back</dt><dd>{total(decided.filter((refund) => refund.status === 'PAID'))}</dd></div>
          </dl>
          <div className="columns lead">
            <section>
              <h2>Refunds to decide</h2>
              <List className="refunds" empty="Nothing is waiting. New requests appear here by themselves.">
                {waiting.map((refund) => <RefundCard key={refund.id} refund={refund} onDecide={decide} />)}
              </List>
              <h2>Decided</h2>
              <List className="decided" empty="Nothing decided yet.">
                {decided.map((refund) => (
                  <li key={refund.id}>
                    <span>{refund.itemName}, {money(refund.amount)}, for {capital(refund.customer)}</span>
                    <span className={`tag ${refund.status}`}>
                      {refund.status === 'PAID' ? 'Approved and paid' : 'Rejected'}
                    </span>
                  </li>
                ))}
              </List>
            </section>
            <aside>
              {data.handovers.length > 0 && (
                <>
                  <h2>Asked for a person</h2>
                  <ol className="log">
                    {data.handovers.map((asked) => (
                      <li key={asked.id}><time>{minute(asked.at)}</time>{capital(asked.customer)}: {asked.message}</li>
                    ))}
                  </ol>
                </>
              )}
              <h2>Activity</h2>
              <List className="log" empty="Nothing yet.">
                {data.activity.map((entry, i) => (
                  <li key={data.activity.length - i}><time>{minute(entry.at)}</time>{inWords(entry)}</li>
                ))}
              </List>
            </aside>
          </div>
        </>
      )}
    </>
  );
}

function List({ className, empty, children }: { className: string; empty: string; children: ReactNode[] }) {
  return <ol className={className}>{children.length ? children : <li className="empty">{empty}</li>}</ol>;
}

function RefundCard({ refund, onDecide }: {
  refund: Refund; onDecide: (refund: Refund, approve: boolean) => Promise<void>;
}) {
  const [busy, setBusy] = useState(false);

  async function choose(approve: boolean) {
    setBusy(true); // Stays busy after a success, until the new list no longer has this card.
    try {
      await onDecide(refund, approve);
    } catch {
      setBusy(false);
    }
  }

  return (
    <li className="refund">
      <div className="refund-head"><strong>{refund.itemName}</strong><span className="amount">{money(refund.amount)}</span></div>
      <p className="meta">
        Request {refund.id} from {capital(refund.customer)}, order {refund.orderId}. The AI chose the
        reason: {REASON[refund.reason]}.
      </p>
      <blockquote>{refund.customerMessage}</blockquote>
      <div className="actions">
        <button type="button" disabled={busy} onClick={() => choose(true)}>Approve and pay</button>
        <button type="button" className="quiet" disabled={busy} onClick={() => choose(false)}>Reject</button>
      </div>
    </li>
  );
}

function inWords({ who: name, action, detail }: Activity) {
  const who = name === 'lead' ? 'The support lead' : capital(name);
  switch (action) {
    case 'list_orders': return `The assistant looked up ${who}’s orders`;
    case 'check_refund': return `The assistant checked a refund for ${who}: ${detail}`;
    case 'request_refund': return `The assistant asked for a refund for ${who}: ${detail}`;
    case 'approve_refund': return `${who} approved ${detail}`;
    case 'reject_refund': return `${who} rejected ${detail}`;
    default: return `${who} ${action} ${detail}`;
  }
}
