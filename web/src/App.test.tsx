import { act, cleanup, render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { StrictMode } from 'react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { App } from './App';

/** Stands in for the order service. A test can change every answer, or keep one back. */
type Answer = unknown | (() => unknown | Promise<unknown>);
let answers: Record<string, Answer>;
let asked: { path: string; token: string | null; body: unknown }[];

class Status { constructor(readonly code: number) {} }

const shoes = { orderId: '1002', status: 'on the way', expectedOn: '2027-01-01', deliveredOn: null,
  items: [{ itemId: '1002-1', name: 'Running shoes', price: 120, finalSale: false }] };
const teapot = { id: 7, customer: 'aisha', orderId: '1001', itemId: '1001-2', itemName: 'Cast iron teapot',
  reason: 'DAMAGED', amount: 57, customerMessage: 'It arrived cracked.', status: 'WAITING' };
const chat = (waiting: boolean, ...lines: [string, string][]) =>
  ({ conversation: 'c1', waiting, lines: lines.map(([from, text]) => ({ from, text })) });

beforeEach(() => {
  asked = [];
  answers = {
    '/api/login': { token: 'token-of-aisha', role: 'customer' },
    '/api/orders': [shoes], '/api/refunds': [], '/api/activity': [], '/api/handovers': [],
  };
  vi.stubGlobal('fetch', async (path: string, init: RequestInit) => {
    const headers = init.headers as Record<string, string>;
    asked.push({ path, token: headers.Authorization ?? null, body: init.body ? JSON.parse(String(init.body)) : null });
    const answer = answers[path];
    const value = typeof answer === 'function' ? await answer() : answer;
    init.signal?.throwIfAborted();
    if (value === undefined) return new Response(null, { status: 404 });
    return value instanceof Status ? new Response(null, { status: value.code }) : Response.json(value);
  });
  vi.useFakeTimers({ shouldAdvanceTime: true });
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

const user = userEvent.setup({ advanceTimers: (ms) => vi.advanceTimersByTime(ms) });
const later = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms));
const button = (name: string | RegExp) => screen.getByRole('button', { name });
const box = () => screen.getByRole<HTMLInputElement>('textbox', { name: 'Your message' });

async function signIn({ shop = 'Lumen Store', person = 'Aisha, customer' } = {}) {
  render(<StrictMode><App /></StrictMode>);
  await user.click(screen.getByRole('radio', { name: new RegExp(shop) }));
  await user.click(screen.getByRole('radio', { name: person }));
  await user.type(screen.getByLabelText('Password'), 'secret');
  await user.click(button('Sign in'));
}

async function signInAsLead() {
  answers['/api/login'] = { token: 'token-of-lead', role: 'lead' };
  await signIn({ shop: 'Tea House', person: 'Support lead' });
}

test('a customer signs in to one shop and sees their own orders', async () => {
  await signIn();
  expect(await screen.findByText('Running shoes')).toBeTruthy();
  expect(screen.getByText('Expected on Jan 1')).toBeTruthy();
  expect(screen.getByRole('heading', { name: 'Lumen Store' })).toBeTruthy();
  expect(asked[0]).toEqual({ path: '/api/login', token: null,
    body: { shop: 'lamp-shop', username: 'aisha', password: 'secret' } });
  expect(asked.slice(1).every((call) => call.token === 'Bearer token-of-aisha')).toBe(true);
});

test('only Lumen Store has a Ben', async () => {
  render(<App />);
  await user.click(screen.getByRole('radio', { name: 'Ben, customer' }));
  await user.click(screen.getByRole('radio', { name: /Tea House/ }));
  expect(screen.queryByRole('radio', { name: 'Ben, customer' })).toBeNull();
  expect(screen.getByRole<HTMLInputElement>('radio', { name: 'Aisha, customer' }).checked).toBe(true);
});

test('a wrong password is explained', async () => {
  answers['/api/login'] = new Status(401);
  await signIn();
  expect(await screen.findByText(/Wrong password/)).toBeTruthy();
});

test('the sign-in is not saved in the browser', async () => {
  await signIn();
  await screen.findByText('Running shoes');
  expect(localStorage.length + sessionStorage.length).toBe(0);
  expect(document.cookie).toBe('');
});

test('a refund closes the chat until a person decides, and then the decision appears', async () => {
  await signIn();
  answers['/api/chat'] = chat(true, ['customer', 'It broke'], ['status', 'Waiting for a person to decide.']);
  answers['/api/chat/c1'] = answers['/api/chat'];
  await user.type(box(), 'It broke{Enter}');
  expect(await screen.findByText('Waiting for a person to decide.')).toBeTruthy();
  expect(box().disabled).toBe(true);
  await later(9000);
  expect(box().disabled).toBe(true);

  answers['/api/chat/c1'] = chat(false, ['customer', 'It broke'], ['status', 'Approved and paid.']);
  answers['/api/refunds'] = [{ ...teapot, orderId: '1002', itemId: '1002-1', status: 'PAID' }];
  await later(4500);
  expect(screen.getByText('Approved and paid.')).toBeTruthy();
  expect(await screen.findByText('Refund paid')).toBeTruthy(); // The order list is up to date too.
  expect(box().disabled).toBe(false);
  const calls = asked.length;
  await later(20000);
  expect(asked.length).toBe(calls); // It stops asking after the decision.
});

test('the next message continues the same conversation', async () => {
  await signIn();
  answers['/api/chat'] = chat(false, ['customer', 'Hi'], ['agent', 'Hello!']);
  await user.type(box(), 'Hi{Enter}');
  await screen.findByText('Hello!');
  expect(box().value).toBe('');
  await user.type(box(), 'Thanks{Enter}');
  const sent = asked.filter((call) => call.path === '/api/chat').map((call) => call.body);
  expect(sent).toEqual([{ conversation: null, message: 'Hi' }, { conversation: 'c1', message: 'Thanks' }]);
});

test('a message that gets no answer can be sent again', async () => {
  await signIn();
  answers['/api/chat'] = new Status(503);
  await user.click(button('Where are my running shoes?'));
  expect(await screen.findByText(/The assistant did not answer/)).toBeTruthy();
  expect(box().value).toBe('Where are my running shoes?');
  expect(button('Send')).toHaveProperty('disabled', false);
});

test('a late answer to an old chat does not appear in a new one', async () => {
  await signIn();
  let answerNow = (_: unknown) => {};
  answers['/api/chat'] = () => new Promise((resolve) => { answerNow = resolve; });
  await user.type(box(), 'Old question{Enter}');
  expect(screen.getByText(/Looking up your orders/)).toBeTruthy();
  await user.click(button('New chat'));
  await act(async () => answerNow(chat(true, ['agent', 'Old answer'])));
  expect(screen.queryByText('Old answer')).toBeNull();
  expect(screen.queryByText('Old question')).toBeNull();
  expect(box().disabled).toBe(false);
});

test('"Get help" starts the message with the right item', async () => {
  await signIn();
  await user.click(await screen.findByRole('button', { name: 'Get help with Running shoes' }));
  expect(box().value).toBe('About my running shoes from order 1002: ');
  expect(document.activeElement).toBe(box());
});

test('markup in a message is shown as text', async () => {
  await signInAsLead();
  answers['/api/refunds'] = [{ ...teapot, customerMessage: '<img src=x onerror=alert(1)>' }];
  await later(4500);
  expect(screen.getByText('<img src=x onerror=alert(1)>')).toBeTruthy();
  expect(document.querySelector('blockquote img')).toBeNull();
});

test('the support lead approves a refund', async () => {
  answers['/api/refunds'] = [teapot];
  answers['/api/refunds/7/decision'] = () => {
    answers['/api/refunds'] = [{ ...teapot, status: 'PAID' }];
    return { ...teapot, status: 'PAID' };
  };
  await signInAsLead();
  await user.click(await screen.findByRole('button', { name: 'Approve and pay' }));
  expect(await screen.findByText('Approved and paid')).toBeTruthy();
  expect(screen.queryByRole('button', { name: 'Approve and pay' })).toBeNull();
  expect(asked.filter((call) => call.path.endsWith('/decision')))
    .toEqual([{ path: '/api/refunds/7/decision', token: 'Bearer token-of-lead', body: { approve: true } }]);
  expect(within(screen.getByText('Paid back').parentElement!).getByText('$57.00')).toBeTruthy();
});

test('the support lead is told when someone else was faster', async () => {
  answers['/api/refunds'] = [teapot];
  answers['/api/refunds/7/decision'] = () => {
    answers['/api/refunds'] = [{ ...teapot, status: 'REJECTED' }];
    return new Status(409);
  };
  await signInAsLead();
  await user.click(await screen.findByRole('button', { name: 'Approve and pay' }));
  expect(await screen.findByText('Someone already decided this refund.')).toBeTruthy();
  expect(await screen.findByText('Rejected')).toBeTruthy();
});

test('a decision that was not saved can be tried again', async () => {
  answers['/api/refunds'] = [teapot];
  answers['/api/refunds/7/decision'] = new Status(500);
  await signInAsLead();
  await user.click(await screen.findByRole('button', { name: 'Reject' }));
  expect(await screen.findByText(/The decision was not saved/)).toBeTruthy();
  expect(button('Reject')).toHaveProperty('disabled', false);
});

test('new requests appear by themselves, also after the service was away', async () => {
  answers['/api/refunds'] = new Status(503);
  await signInAsLead();
  expect(await screen.findByText('The list could not be loaded.')).toBeTruthy();
  answers['/api/refunds'] = [teapot];
  await later(4500);
  expect(screen.getByText('Cast iron teapot')).toBeTruthy();
  expect(screen.queryByText('The list could not be loaded.')).toBeNull();
});

test('an expired session signs out, and the next person sees nothing of it', async () => {
  await signIn();
  await screen.findByText('Running shoes');
  answers['/api/chat'] = new Status(401);
  await user.type(box(), 'Hello?{Enter}');
  expect(await screen.findByText('Your session ended. Sign in again.')).toBeTruthy();
  expect(screen.queryByText('Running shoes')).toBeNull();
  expect(screen.getByLabelText<HTMLInputElement>('Password').value).toBe('');
});

test('signing out stops asking the service', async () => {
  await signInAsLead();
  await screen.findByText('Refunds to decide');
  await user.click(button('Sign out'));
  const calls = asked.length;
  await later(20000);
  expect(asked.length).toBe(calls);
});
