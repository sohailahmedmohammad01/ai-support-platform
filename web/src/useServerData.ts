import { useCallback, useEffect, useEffectEvent, useState } from 'react';

/**
 * Loads data when a part of the page appears, and again after refresh(). With `every`, it also repeats.
 *
 * A new load cancels the one before it, so a slow old answer can never replace a newer one. The next
 * repeat is planned only after an answer, so a slow service isn't asked again and again.
 */
export function useServerData<T>(load: (signal: AbortSignal) => Promise<T>, every?: number) {
  const [data, setData] = useState<T>();
  const [failed, setFailed] = useState(false);
  const [round, setRound] = useState(0);
  const refresh = useCallback(() => setRound((n) => n + 1), []);
  const latestLoad = useEffectEvent(load);

  useEffect(() => {
    const stop = new AbortController();
    let timer: ReturnType<typeof setTimeout> | undefined;
    async function run() {
      try {
        const loaded = await latestLoad(stop.signal);
        if (stop.signal.aborted) return;
        setData(loaded);
        setFailed(false);
      } catch {
        if (stop.signal.aborted) return;
        setFailed(true);
      }
      if (every) timer = setTimeout(run, every);
    }
    void run();
    return () => {
      stop.abort();
      clearTimeout(timer);
    };
  }, [round, every]);

  return { data, failed, refresh };
}
