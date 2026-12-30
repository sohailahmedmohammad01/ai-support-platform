import { useRef, useState } from 'react';
import type { Api, Item, Order, Refund } from './api';
import { Chat } from './Chat';
import { capital, day, money } from './shops';
import { useServerData } from './useServerData';

const STEPS = { 'on the way': 2, late: 2, delivered: 3 };
const REFUND = { WAITING: 'Refund waiting', PAID: 'Refund paid', REJECTED: 'Refund not approved' };

export function Customer({ api, ideas, onWorking }: {
  api: Api; ideas: string[]; onWorking: (working: boolean) => void;
}) {
  const { data, failed, refresh } = useServerData(async (signal) => {
    const [orders, refunds] = await Promise.all([api.orders(signal), api.refunds(signal)]);
    return { orders, refunds };
  });
  const [chatNumber, setChatNumber] = useState(1);
  const [draft, setDraft] = useState('');
  const input = useRef<HTMLInputElement>(null);

  function getHelp(order: Order, item: Item) {
    if (!input.current || input.current.disabled) return;
    setDraft(`About my ${item.name.toLowerCase()} from order ${order.orderId}: `);
    input.current.focus();
  }

  function newChat() {
    setChatNumber((n) => n + 1);
    setDraft('');
    onWorking(false);
  }

  return (
    <>
      <p className="message" role="status">{failed ? 'Your orders could not be loaded.' : ''}</p>
      <div className="columns">
        <aside aria-labelledby="orders-title">
          <h2 id="orders-title">Your orders</h2>
          <ol className="orders">
            {data?.orders.map((order) => (
              <OrderCard key={order.orderId} order={order} refunds={data.refunds} onHelp={getHelp} />
            ))}
          </ol>
        </aside>
        {/* The key makes "New chat" a completely new chat, so a late answer to the old one can't show up in it. */}
        <Chat key={chatNumber} api={api} ideas={ideas} draft={draft} onDraft={setDraft} input={input}
          onNew={newChat} onAnswer={refresh} onWorking={onWorking} />
      </div>
    </>
  );
}

function OrderCard({ order, refunds, onHelp }: {
  order: Order; refunds: Refund[]; onHelp: (order: Order, item: Item) => void;
}) {
  const late = order.status === 'late';
  return (
    <li className="order">
      <div className="order-head">
        <strong>Order {order.orderId}</strong>
        <span className={`tag ${order.status}`}>{capital(order.status)}</span>
      </div>
      {/* Hidden from screen readers, because the words next to it say the same. */}
      <div className={late ? 'track late' : 'track'} aria-hidden="true">
        {[1, 2, 3].map((step) => <i key={step} className={step <= STEPS[order.status] ? 'done' : ''} />)}
      </div>
      <small>
        {order.deliveredOn ? `Delivered on ${day(order.deliveredOn)}`
          : `${late ? 'Was expected' : 'Expected'} on ${day(order.expectedOn)}`}
      </small>
      {order.items.map((item) => {
        const refund = refunds.find((r) => r.orderId === order.orderId && r.itemId === item.itemId);
        return (
          <div className="order-item" key={item.itemId}>
            <span>{item.name}<small>{money(item.price)}{item.finalSale && ', final sale'}</small></span>
            {refund
              ? <span className={`tag ${refund.status}`}>{REFUND[refund.status]}</span>
              : <button type="button" className="quiet" aria-label={`Get help with ${item.name}`}
                  onClick={() => onHelp(order, item)}>Get help</button>}
          </div>
        );
      })}
    </li>
  );
}
