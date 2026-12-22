import { useEffect, useRef, useState, useSyncExternalStore } from 'react';

const still = matchMedia('(prefers-reduced-motion: reduce)');
const onStill = (changed: () => void) => {
  still.addEventListener('change', changed);
  return () => still.removeEventListener('change', changed);
};

/** Whether the reader asked their system for less motion. */
export const useStill = () => useSyncExternalStore(onStill, () => still.matches);

/** The width of an element, in whole pixels. */
export function useWidth<T extends HTMLElement>() {
  const ref = useRef<T>(null);
  const [width, setWidth] = useState(0);
  useEffect(() => {
    const observer = new ResizeObserver(([entry]) => setWidth(Math.round(entry!.contentRect.width)));
    observer.observe(ref.current!);
    return () => observer.disconnect();
  }, []);
  return [ref, width] as const;
}

/** Counts from the number shown to the new one, so that a change is seen and not only read. */
export function useCount(target: number): number {
  const reduced = useStill();
  const [shown, setShown] = useState(target);
  const from = useRef(target);
  useEffect(() => {
    if (reduced) {
      from.current = target;
      setShown(target);
      return;
    }
    const start = from.current;
    let frame = 0;
    let began = 0;
    const step = (now: number) => {
      began ||= now;
      const part = Math.min(1, (now - began) / 500);
      from.current = Math.round(start + (target - start) * (1 - (1 - part) ** 3));
      setShown(from.current);
      if (part < 1) {
        frame = requestAnimationFrame(step);
      }
    };
    frame = requestAnimationFrame(step);
    return () => cancelAnimationFrame(frame);
  }, [target, reduced]);
  return shown;
}

/** Steps from 0 to `length`, at most three seconds in all. Rests at the end until somebody plays it. */
export function useReplay(length: number, playAtOnce: boolean) {
  const reduced = useStill();
  const [playing, setPlaying] = useState(playAtOnce && !reduced);
  // null is the end, wherever that is: the length changes while the application is used.
  const [stopped, setStopped] = useState<number | null>(playing ? 0 : null);
  const position = useRef(0);

  useEffect(() => {
    if (!playing) {
      return;
    }
    const each = Math.min(160, 3000 / length);
    const first = position.current;
    let frame = 0;
    let began = 0;
    const step = (now: number) => {
      began ||= now;
      const next = first + Math.floor((now - began) / each);
      if (next >= length) {
        setStopped(null);
        setPlaying(false);
        return;
      }
      position.current = next;
      setStopped(next); // React skips the render while the number stays the same.
      frame = requestAnimationFrame(step);
    };
    frame = requestAnimationFrame(step);
    return () => cancelAnimationFrame(frame);
  }, [playing, length]);

  const seek = (to: number) => {
    setPlaying(false);
    position.current = to;
    setStopped(to >= length ? null : to);
  };
  const toggle = () => {
    if (!playing && stopped === null) {
      position.current = 0;
      setStopped(0);
    }
    setPlaying(!playing);
  };
  return { at: Math.min(stopped ?? length, length), playing, toggle, seek };
}
