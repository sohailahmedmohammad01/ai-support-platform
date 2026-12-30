import { useMemo, useState } from 'react';
import { createApi, type ShopId } from './api';
import { Banner } from './Banner';
import { Customer } from './Customer';
import { Desk } from './Desk';
import { capital, SHOPS } from './shops';
import { type Session, SignIn } from './SignIn';

export function App() {
  const [shop, setShop] = useState<ShopId>('lamp-shop');
  const [session, setSession] = useState<Session | null>(null); // In memory only, so it is gone when the page closes.
  const [notice, setNotice] = useState('');
  const [working, setWorking] = useState(false);

  function signOut(why = '') {
    setSession(null); // Removes everything the person saw, because nothing of it is kept up here.
    setWorking(false);
    setNotice(why);
  }

  const token = session?.token;
  const api = useMemo(
    () => (token ? createApi(token, () => signOut('Your session ended. Sign in again.')) : null), [token]);

  if (!session || !api) {
    return (
      <div className="app" data-shop={shop}>
        <Banner shop={shop} kicker="AI Support Platform" title="Two shops, one system"
          tagline="Pick a shop and see its support desk. Each one has its own rules, orders and look." />
        <main className="wide">
          <SignIn shop={shop} onShop={setShop} onSignIn={setSession} notice={notice} />
        </main>
      </div>
    );
  }

  const name = session.lead ? 'Support lead' : capital(session.person);
  return (
    <div className={working ? 'app working' : 'app'} data-shop={shop}>
      <Banner shop={shop} kicker={session.lead ? 'Support desk' : 'Customer support'} title={SHOPS[shop].name}
        tagline={session.lead ? 'The assistant prepares refunds. You decide each one.' : `Hello ${name}. How can we help?`}>
        <div className="bar">
          <span>Signed in as <strong>{name}</strong></span>
          <button type="button" className="quiet" onClick={() => signOut()}>Sign out</button>
        </div>
      </Banner>
      <main className="wide">
        {session.lead
          ? <Desk api={api} />
          : <Customer api={api} ideas={(session.person === 'ben' && SHOPS[shop].ideasForBen) || SHOPS[shop].ideas}
              onWorking={setWorking} />}
      </main>
    </div>
  );
}
