import { createContext, useCallback, useContext, useMemo, useRef, useState, type ReactNode } from 'react';
import { messageOf } from './useGet';

type Toast = { id: number; text: string; error: boolean };
interface Toasts { show: (text: string) => void; fail: (error: unknown) => void; attempt: (action: () => Promise<unknown>, success?: string) => Promise<boolean> }

const Context = createContext<Toasts | null>(null);

export function ToastProvider({ children }: { children: ReactNode }) {
  const [toasts, setToasts] = useState<Toast[]>([]);
  const next = useRef(0);
  const add = useCallback((text: string, error: boolean) => {
    const id = next.current++;
    setToasts((all) => [...all.slice(-3), { id, text, error }]);
    setTimeout(() => setToasts((all) => all.filter((t) => t.id !== id)), error ? 8000 : 4000);
  }, []);
  const value = useMemo<Toasts>(() => ({
    show: (text) => add(text, false),
    fail: (error) => add(messageOf(error), true),
    attempt: async (action, success) => {
      try {
        await action();
        if (success) add(success, false);
        return true;
      } catch (error) {
        add(messageOf(error), true);
        return false;
      }
    },
  }), [add]);
  return (
    <Context.Provider value={value}>
      {children}
      <div className="toasts" role="status" aria-live="polite">
        {toasts.map((t) => (
          <div key={t.id} className={t.error ? 'toast error' : 'toast'}>
            <span>{t.text}</span>
            <button className="plain" aria-label="Dismiss" onClick={() => setToasts((all) => all.filter((x) => x.id !== t.id))}>×</button>
          </div>
        ))}
      </div>
    </Context.Provider>
  );
}

export const useToast = () => useContext(Context)!;
