import { useEffect, useState } from 'react';
import { remember, type Memory, type Report } from './report';

const EVERY = 2000;
const STORE = 'fetchwise:' + location.pathname;

function load(): Memory {
  try {
    return JSON.parse(localStorage.getItem(STORE) ?? '{}') as Memory;
  } catch {
    return {};
  }
}

function save(memory: Memory) {
  try {
    localStorage.setItem(STORE, JSON.stringify(memory));
  } catch {
    // Storage is full or blocked: only the comparison with the run before is lost.
  }
}

/** Asks the application for its report again and again, and keeps the last one while it restarts. */
export function useReport() {
  const [memory, setMemory] = useState<Memory>(load);
  const [online, setOnline] = useState<boolean | null>(null);

  useEffect(() => {
    let timer = 0;
    let stopped = false;
    const ask = async () => {
      if (!document.hidden) {
        try {
          const response = await fetch('report.json', { signal: AbortSignal.timeout(5000) });
          if (!response.ok) {
            throw new Error(String(response.status));
          }
          const latest = (await response.json()) as Report;
          if (stopped) {
            return;
          }
          setOnline(true);
          setMemory(before => {
            const after = remember(before, latest);
            save(after);
            return after;
          });
        } catch {
          if (!stopped) {
            setOnline(false);
          }
        }
      }
      if (!stopped) {
        timer = window.setTimeout(ask, EVERY);
      }
    };
    void ask();
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, []);

  return { ...memory, online };
}
