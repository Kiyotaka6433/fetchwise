import { memo, type CSSProperties } from 'react';
import { useWidth } from './hooks';
import { idOf, perCall, type Finding } from './report';
import { count, nameOf, number, place, unitOf } from './text';
import { fitting, leftOf, scaleOf } from './view';

/** A tower narrower than this, with its gap, is hard to point at. */
const LEAST = 28;

interface Props {
  findings: Finding[];
  /** Left after searching and filtering; the others fade. */
  visible: ReadonlySet<string>;
  tried: ReadonlySet<string>;
  selected: string | null;
  pointed: string | null;
  onPoint: (id: string | null) => void;
  onChoose: (id: string) => void;
}

/**
 * Every query is a line. A wide tower ran many queries in all, a tall one many in each request.
 * The list below says the same in words, so this picture is hidden from screen readers.
 */
export const Skyline = memo(function Skyline({ findings, visible, tried, selected, pointed, onPoint, onChoose }: Props) {
  const [ref, width] = useWidth<HTMLDivElement>();
  const drawn = fitting(findings, width === 0 ? findings.length : Math.max(1, Math.floor(width / LEAST)));
  let all = 0;
  let tallest = 1;
  for (const f of drawn) {
    all += f.extraQueries;
    tallest = Math.max(tallest, perCall(f));
  }
  const scale = scaleOf(all, width - drawn.length * 8);
  const shown = findings.find(f => idOf(f) === pointed) ?? findings.find(f => idOf(f) === selected);

  return (
    <div className="skyline" aria-hidden="true">
      <div className="towers" ref={ref} onPointerLeave={() => onPoint(null)}>
        {drawn.map(f => {
          const id = idOf(f);
          const rest = leftOf(f, tried) / f.avoidableQueries;
          const needed = f.extraQueries - f.avoidableQueries;
          const style = {
            // The square root, so that one extreme place doesn't flatten the others.
            flexGrow: f.extraQueries,
            '--rest': rest,
            '--tall': `${Math.max(12, 100 * Math.sqrt(perCall(f) / tallest))}%`,
          } as CSSProperties;
          return (
            <button
              key={id} type="button" tabIndex={-1} style={style}
              className={['tower', shown === f ? 'shown' : '', visible.has(id) ? '' : 'faded'].join(' ')}
              onPointerEnter={() => onPoint(id)} onClick={() => onChoose(id)}
            >
              <Lines kind="needed" queries={needed} scale={scale} />
              <Lines kind="wasted" queries={f.avoidableQueries} scale={scale} />
            </button>
          );
        })}
      </div>
      <p className="readout">
        {shown ? (
          <>
            <b>{nameOf(shown)}</b> in {place(shown.endpoint)}: {count(shown.avoidableQueries, 'query', 'queries')} not
            needed, about {number(Math.round((10 * shown.avoidableQueries) / shown.affectedCalls) / 10)} per {unitOf(shown)}
          </>
        ) : null}
      </p>
      <p className="key">
        <span className="wasted">Not needed</span>
        <span className="needed">Needed</span>
        <span>{scale === 1 ? 'Each line is one query' : `Each line is ${number(scale)} queries`}. Taller means more per request.</span>
        {drawn.length < findings.length ? <span>{number(findings.length - drawn.length)} smaller places are only in the list.</span> : null}
      </p>
    </div>
  );
});

function Lines({ kind, queries, scale }: { kind: 'needed' | 'wasted'; queries: number; scale: number }) {
  return queries > 0
    ? <i className={kind} style={{ flexGrow: queries, '--step': `${100 / Math.max(1, Math.round(queries / scale))}%` } as CSSProperties} />
    : null;
}
