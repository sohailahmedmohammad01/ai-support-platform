import { type FormEvent, useState } from 'react';
import { ApiError, login, type Person, type ShopId } from './api';
import { capital, SHOP_IDS, SHOPS } from './shops';

export interface Session { token: string; person: Person; lead: boolean }

const label = (person: Person) => (person === 'lead' ? 'Support lead' : `${capital(person)}, customer`);

export function SignIn({ shop, onShop, onSignIn, notice }: {
  shop: ShopId; onShop: (shop: ShopId) => void; onSignIn: (session: Session) => void; notice: string;
}) {
  const [chosen, setChosen] = useState<Person>('aisha');
  const [message, setMessage] = useState(notice);
  const [busy, setBusy] = useState(false);
  const people = SHOPS[shop].people;
  const person = people.includes(chosen) ? chosen : 'aisha'; // Only Lumen Store has a Ben.

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const password = String(new FormData(event.currentTarget).get('password'));
    setMessage('');
    setBusy(true);
    try {
      const { token, role } = await login(shop, person, password);
      onSignIn({ token, person, lead: role === 'lead' }); // Only for show. The service enforces the role.
    } catch (error) {
      setMessage(error instanceof ApiError && error.status === 401
        ? 'Wrong password. It is DEMO_PASSWORD in your .env file.'
        : 'Sign-in is not working. Check that the order service is running.');
      setBusy(false);
    }
  }

  return (
    <>
      <p className="message" role="status">{message}</p>
      <div className="entrance">
        <form className="login" onSubmit={submit}>
          <fieldset className="shops" disabled={busy}>
            <legend>Choose a shop</legend>
            {SHOP_IDS.map((id) => (
              <label className="card" key={id}>
                <input type="radio" name="shop" value={id} checked={id === shop} onChange={() => onShop(id)} />
                <span className={`swatch ${id}`} />
                <span><strong>{SHOPS[id].name}</strong><small>{SHOPS[id].about}</small></span>
              </label>
            ))}
          </fieldset>
          <fieldset className="people" disabled={busy}>
            <legend>Sign in as</legend>
            {people.map((id) => (
              <label key={id}>
                <input type="radio" name="person" value={id} checked={id === person} onChange={() => setChosen(id)} />
                <span>{label(id)}</span>
              </label>
            ))}
          </fieldset>
          <div className="enter">
            <label>Password
              <input name="password" type="password" autoComplete="current-password" required />
            </label>
            <button disabled={busy}>Sign in</button>
          </div>
          <p className="meta">Everything here is made up: the shops, the orders and the money.</p>
        </form>
        <section className="story" aria-labelledby="story-title">
          <h2 id="story-title">How a refund works here</h2>
          <ol>
            <li><strong>The customer explains</strong>The assistant finds the order and reads the shop's own rules.</li>
            <li><strong>The shop's code checks</strong>Java applies the rules and works out the amount. The AI can't change it.</li>
            <li><strong>A person decides</strong>The support lead approves or rejects, and the customer sees it in the chat.</li>
          </ol>
        </section>
      </div>
    </>
  );
}
