/** What the order service sends, and the only place that calls it. */
export type ShopId = 'lamp-shop' | 'tea-shop';
export type Person = 'aisha' | 'ben' | 'lead';

export interface Item { itemId: string; name: string; price: number; finalSale: boolean }

export interface Order {
  orderId: string;
  status: 'on the way' | 'late' | 'delivered';
  expectedOn: string;
  deliveredOn: string | null;
  items: Item[];
}

export interface Refund {
  id: number;
  customer: string;
  orderId: string;
  itemId: string;
  itemName: string;
  reason: 'DAMAGED' | 'WRONG_ITEM' | 'NOT_ARRIVED' | 'CHANGED_MIND';
  amount: number;
  customerMessage: string;
  status: 'WAITING' | 'PAID' | 'REJECTED';
}

export interface Line { from: 'customer' | 'agent' | 'status'; text: string }
export interface Conversation { conversation: string; waiting: boolean; lines: Line[] }
export interface Activity { at: string; who: string; action: string; detail: string }
export interface Handover { id: number; at: string; customer: string; message: string }

export class ApiError extends Error {
  constructor(readonly status: number) {
    super(`The service answered ${status}`);
  }
}

async function request<T>(path: string, options: { token?: string; body?: unknown; signal?: AbortSignal }): Promise<T> {
  const headers: Record<string, string> = {};
  if (options.token) headers.Authorization = `Bearer ${options.token}`;
  if (options.body) headers['Content-Type'] = 'application/json';
  const response = await fetch(path, {
    method: options.body ? 'POST' : 'GET',
    headers,
    body: options.body ? JSON.stringify(options.body) : undefined,
    signal: options.signal,
  });
  if (!response.ok) throw new ApiError(response.status);
  return response.json() as Promise<T>;
}

export function login(shop: ShopId, username: Person, password: string) {
  return request<{ token: string; role: 'customer' | 'lead' }>('/api/login', { body: { shop, username, password } });
}

export type Api = ReturnType<typeof createApi>;

/** The calls of one signed-in person. onExpired runs when the service no longer accepts the token. */
export function createApi(token: string, onExpired: () => void) {
  async function call<T>(path: string, signal?: AbortSignal, body?: unknown): Promise<T> {
    try {
      return await request<T>(path, { token, body, signal });
    } catch (error) {
      if (error instanceof ApiError && error.status === 401 && !signal?.aborted) onExpired();
      throw error;
    }
  }
  return {
    orders: (signal: AbortSignal) => call<Order[]>('/api/orders', signal),
    refunds: (signal: AbortSignal) => call<Refund[]>('/api/refunds', signal),
    activity: (signal: AbortSignal) => call<Activity[]>('/api/activity', signal),
    handovers: (signal: AbortSignal) => call<Handover[]>('/api/handovers', signal),
    chat: (conversation: string, signal: AbortSignal) => call<Conversation>(`/api/chat/${conversation}`, signal),
    send: (conversation: string | null, message: string, signal: AbortSignal) =>
      call<Conversation>('/api/chat', signal, { conversation, message }),
    decide: (refund: number, approve: boolean) =>
      call<Refund>(`/api/refunds/${refund}/decision`, undefined, { approve }),
  };
}
