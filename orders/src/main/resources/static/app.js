const $ = (id) => document.getElementById(id);
const SHOPS = {
  'lamp-shop': {
    name: 'Lumen Store',
    ideas: ['Where are my running shoes?', 'How long is the warranty on headphones?', 'My headphones arrived broken, I want a refund.'],
    ben: ['Where is my winter jacket?', 'How long is the warranty on a speaker?', 'My coffee grinder arrived broken, I want a refund.'],
  },
  'tea-shop': {
    name: 'Tea House',
    ideas: ['Where is my matcha whisk?', 'How hot should the water be for green tea?', 'My teapot arrived cracked, I want my money back.'],
  },
};
const REFUND = { WAITING: 'Refund waiting', PAID: 'Refund paid', REJECTED: 'Refund not approved' };
const REASON = { DAMAGED: 'damaged', WRONG_ITEM: 'wrong item', NOT_ARRIVED: 'not arrived', CHANGED_MIND: 'changed mind' };
let token = null; // Kept in memory only, so it is gone when the page closes.
let conversation = null;
let timer = null;

async function call(path, body) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const response = await fetch(path, body ? { method: 'POST', headers, body: JSON.stringify(body) } : { headers });
  if (!response.ok) throw Object.assign(new Error(), { status: response.status });
  return response.json();
}

function make(tag, className, content = '') {
  const element = document.createElement(tag);
  if (className) element.className = className;
  if (Array.isArray(content)) element.append(...content);
  else element.textContent = content; // Never innerHTML: messages are not trusted markup.
  return element;
}

const money = (amount) => `$${amount.toFixed(2)}`;
const day = (date) => new Date(`${date}T00:00`).toLocaleDateString('en', { month: 'short', day: 'numeric' });
const capital = (name) => name[0].toUpperCase() + name.slice(1);
const chosen = (name) => document.querySelector(`input[name=${name}]:checked`).value;

function banner(kicker, title, tagline) {
  $('kicker').textContent = kicker;
  $('shop-name').textContent = title;
  $('tagline').textContent = tagline;
}

function signOut(message = '') {
  clearInterval(timer);
  token = null;
  $('entrance').hidden = false;
  $('bar').hidden = $('customer').hidden = $('desk').hidden = true;
  $('password').value = '';
  $('orders').replaceChildren(); // The next person must not see any of it.
  for (const id of ['waiting', 'decided', 'activity', 'handovers', 'numbers']) $(id).replaceChildren();
  $('message').textContent = message;
  banner('AI Support Platform', 'Two shops, one system',
    'Pick a shop and see its support desk. Each one has its own rules, orders and look.');
  newChat();
}

function problem(error, text) {
  if (error.status === 401) signOut('Your session ended. Sign in again.');
  else $('message').textContent = text;
}

// Sign-in

function showShop() {
  const shop = chosen('shop');
  document.body.dataset.shop = shop;
  $('ben').hidden = shop !== 'lamp-shop'; // Only Lumen Store has a Ben.
  if ($('ben').hidden && chosen('person') === 'ben') document.querySelector('input[value=aisha]').checked = true;
}

$('login').addEventListener('change', showShop);
showShop(); // Browsers can restore an earlier choice after a reload.

$('login').addEventListener('submit', async (event) => {
  event.preventDefault();
  $('message').textContent = '';
  const [shop, username] = [chosen('shop'), chosen('person')];
  try {
    const result = await call('/api/login', { shop, username, password: $('password').value });
    token = result.token;
    const lead = result.role === 'lead'; // Only for show. The service enforces it.
    const name = capital(username);
    $('who').textContent = lead ? 'Support lead' : name;
    banner(lead ? 'Support desk' : 'Customer support', SHOPS[shop].name,
      lead ? 'The assistant prepares refunds. You decide each one.' : `Hello ${name}. How can we help?`);
    $('entrance').hidden = true;
    $('bar').hidden = false;
    $('customer').hidden = lead;
    $('desk').hidden = !lead;
    if (lead) {
      shown = '';
      await showDesk();
      if (token) timer = setInterval(showDesk, 4000);
    } else {
      const ideas = SHOPS[shop][username] || SHOPS[shop].ideas;
      $('ideas').replaceChildren(...ideas.map((idea) => {
        const button = make('button', 'quiet', idea);
        button.type = 'button';
        button.onclick = () => ask(idea);
        return button;
      }));
      await showOrders();
      $('text').focus({ preventScroll: true });
    }
  } catch (error) {
    token = null;
    $('message').textContent = error.status === 401
      ? 'Wrong password. It is DEMO_PASSWORD in your .env file.'
      : 'Sign-in is not working. Check that the order service is running.';
  }
});

$('logout').addEventListener('click', () => signOut());

// Customer

function orderCard(order, refunds) {
  const steps = { 'on the way': 2, late: 2, delivered: 3 }[order.status];
  const track = make('div', `track${order.status === 'late' ? ' late' : ''}`,
    [1, 2, 3].map((step) => make('i', step <= steps ? 'done' : '')));
  track.setAttribute('aria-hidden', 'true'); // The words next to it say the same.
  const when = order.deliveredOn ? `Delivered on ${day(order.deliveredOn)}`
    : order.status === 'late' ? `Was expected on ${day(order.expectedOn)}` : `Expected on ${day(order.expectedOn)}`;
  const items = order.items.map((item) => {
    const refund = refunds.find((r) => r.orderId === order.orderId && r.itemId === item.itemId);
    const help = make('button', 'quiet', 'Get help');
    help.type = 'button';
    help.setAttribute('aria-label', `Get help with ${item.name}`);
    help.onclick = () => {
      if ($('text').disabled) return;
      $('text').value = `About my ${item.name.toLowerCase()} from order ${order.orderId}: `;
      $('text').focus();
    };
    return make('div', 'order-item', [
      make('span', '', [item.name, make('small', '', money(item.price) + (item.finalSale ? ', final sale' : ''))]),
      refund ? make('span', `tag ${refund.status}`, REFUND[refund.status]) : help,
    ]);
  });
  return make('li', 'order', [
    make('div', 'order-head', [make('strong', '', `Order ${order.orderId}`),
      make('span', `tag ${order.status}`, order.status[0].toUpperCase() + order.status.slice(1))]),
    track, make('small', '', when), ...items,
  ]);
}

async function showOrders() {
  const user = token;
  try {
    const [orders, refunds] = await Promise.all([call('/api/orders'), call('/api/refunds')]);
    if (user === token) $('orders').replaceChildren(...orders.map((order) => orderCard(order, refunds)));
  } catch (error) {
    if (user === token) problem(error, 'Your orders could not be loaded.');
  }
}

function newChat() {
  clearInterval(timer);
  conversation = null;
  $('lines').replaceChildren();
  $('welcome').hidden = false;
  document.body.classList.remove('working');
  setWaiting(false);
}

function setWaiting(waiting) {
  $('text').disabled = waiting;
  $('text').placeholder = waiting && !document.body.classList.contains('working')
    ? 'You can write again after the decision' : 'Write a message';
  $('send').querySelector('button').disabled = waiting;
}

function toEnd() {
  $('scroll').scrollTop = $('scroll').scrollHeight;
}

function showChat(chat) {
  conversation = chat.conversation;
  $('welcome').hidden = true;
  $('lines').replaceChildren(...chat.lines.map((line, i) => make('li',
    line.from === 'status' && !(chat.waiting && i === chat.lines.length - 1) ? 'status done' : line.from, line.text)));
  setWaiting(chat.waiting);
  toEnd();
  clearInterval(timer);
  if (chat.waiting) timer = setInterval(checkDecision, 4000);
}

async function checkDecision() {
  const open = conversation;
  try {
    const chat = await call(`/api/chat/${open}`);
    if (open === conversation && !chat.waiting) {
      showChat(chat);
      await showOrders();
    }
  } catch (error) {
    if (error.status === 401) signOut('Your session ended. Sign in again.');
  }
}

async function ask(text) {
  if ($('text').disabled) return;
  $('message').textContent = '';
  $('welcome').hidden = true;
  document.body.classList.add('working');
  setWaiting(true);
  const mine = make('li', 'customer', text);
  const busy = make('li', 'busy', 'Looking up your orders and the shop\u2019s rules\u2026');
  $('lines').append(mine, busy);
  toEnd();
  const user = token;
  const open = conversation;
  const current = () => user === token && open === conversation && mine.isConnected; // Else signed out or a new chat.
  try {
    const chat = await call('/api/chat', { conversation, message: text });
    if (!current()) return;
    document.body.classList.remove('working');
    $('text').value = '';
    showChat(chat);
    await showOrders();
    if (!chat.waiting) $('text').focus({ preventScroll: true });
  } catch (error) {
    if (!current()) return;
    document.body.classList.remove('working');
    mine.remove();
    busy.remove();
    $('welcome').hidden = $('lines').children.length > 0;
    setWaiting(false);
    $('text').value = text;
    problem(error, 'The assistant did not answer. Check that the assistant and the model are running, then try again.');
  }
}

$('send').addEventListener('submit', (event) => {
  event.preventDefault();
  const text = $('text').value.trim();
  if (text) ask(text);
});

$('new-chat').addEventListener('click', () => { newChat(); $('text').value = ''; $('text').focus(); });

// Support lead

function refundCard(refund) {
  const approve = make('button', '', 'Approve and pay');
  const reject = make('button', 'quiet', 'Reject');
  const actions = make('div', 'actions', [approve, reject]);
  approve.onclick = () => decide(refund.id, true, actions);
  reject.onclick = () => decide(refund.id, false, actions);
  return make('li', 'refund', [
    make('div', 'refund-head', [make('strong', '', refund.itemName), make('span', 'amount', money(refund.amount))]),
    make('p', 'meta', `Request ${refund.id} from ${capital(refund.customer)}, order ${refund.orderId}. The AI chose the reason: ${REASON[refund.reason]}.`),
    make('blockquote', '', refund.customerMessage),
    actions,
  ]);
}

function decidedRow(refund) {
  return make('li', '', [
    make('span', '', `${refund.itemName}, ${money(refund.amount)}, for ${capital(refund.customer)}`),
    make('span', `tag ${refund.status}`, refund.status === 'PAID' ? 'Approved and paid' : 'Rejected'),
  ]);
}

async function decide(id, approve, actions) {
  actions.querySelectorAll('button').forEach((button) => { button.disabled = true; });
  $('message').textContent = '';
  try {
    await call(`/api/refunds/${id}/decision`, { approve });
  } catch (error) {
    problem(error, error.status === 409 ? 'Someone already decided this refund.' : 'The decision was not saved. Try again.');
  }
  if (token) await showDesk();
}

function activityLine({ at, who: name, action, detail }) {
  const who = name === 'lead' ? 'The support lead' : capital(name);
  const words = {
    list_orders: `The assistant looked up ${who}\u2019s orders`,
    check_refund: `The assistant checked a refund for ${who}: ${detail}`,
    request_refund: `The assistant asked for a refund for ${who}: ${detail}`,
    approve_refund: `${who} approved ${detail}`,
    reject_refund: `${who} rejected ${detail}`,
  };
  return make('li', '', [make('time', '', at.slice(0, 19).replace('T', ' ')), words[action] || `${who} ${action} ${detail}`]);
}

let shown = '';
async function showDesk() {
  const user = token;
  try {
    const [refunds, activity, handovers] = await Promise.all(
      [call('/api/refunds'), call('/api/activity'), call('/api/handovers')]);
    if (user !== token) return;
    const next = JSON.stringify([refunds, activity, handovers]);
    if (next === shown) return; // Nothing new, so keep the keyboard focus.
    shown = next;
    const fill = (id, items, empty) => $(id).replaceChildren(...(items.length ? items : [make('li', 'empty', empty)]));
    const waiting = refunds.filter((r) => r.status === 'WAITING');
    const paid = refunds.filter((r) => r.status === 'PAID');
    const sum = (list) => money(list.reduce((total, r) => total + r.amount, 0));
    $('numbers').replaceChildren(...[
      ['Waiting for you', waiting.length], ['Amount waiting', sum(waiting)], ['Paid back', sum(paid)],
    ].map(([label, value]) => make('div', '', [make('dt', '', label), make('dd', '', String(value))])));
    fill('waiting', waiting.map(refundCard), 'Nothing is waiting. New requests appear here by themselves.');
    fill('decided', refunds.filter((r) => r.status !== 'WAITING').map(decidedRow), 'Nothing decided yet.');
    fill('activity', activity.map(activityLine), 'Nothing yet.');
    $('handover-part').hidden = !handovers.length;
    fill('handovers', handovers.map((h) => make('li', '',
      [make('time', '', h.at.slice(0, 19).replace('T', ' ')), `${capital(h.customer)}: ${h.message}`])), '');
  } catch (error) {
    if (user === token) problem(error, 'The list could not be loaded.');
  }
}
