import { useEffect, useState } from 'react';
import { remember, type Memory, type Report } from './report';

const EVERY = 2000;
const STORE = 'fetchwise:1:' + location.pathname;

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
    let last = '';
    const ask = async () => {
      if (!document.hidden) {
        try {
          const response = await fetch('report.json', { signal: AbortSignal.timeout(5000) });
          if (!response.ok) {
            throw new Error(String(response.status));
          }
          const text = await response.text();
          if (stopped) {
            return;
          }
          setOnline(true);
          if (text === last) {
            return; // Nothing new, so nothing to draw.
          }
          const latest = JSON.parse(text) as Report;
          last = text;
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
    };
    const again = async () => {
      await ask();
      if (!stopped) {
        timer = window.setTimeout(again, EVERY);
      }
    };
    void again();
    return () => {
      stopped = true;
      clearTimeout(timer);
    };
  }, []);

  return { ...memory, online };
}
