import { useMemo } from 'react';
import { useReplay } from './hooks';
import type { Finding } from './report';
import { count, number, unitOf } from './text';
import { blocksOf, replayOf, type Step } from './view';

const MOST_BLOCKS = 60;
/** So that the blocks of a short request don't grow into slabs. */
const LEAST_COLUMNS = 14;

/** One average request, query by query, next to the same request with the fix. */
export function Replay({ finding, playAtOnce }: { finding: Finding; playAtOnce: boolean }) {
  const { now, fixed } = useMemo(() => replayOf(finding), [finding]);
  const { at, playing, toggle, seek } = useReplay(now.length, playAtOnce);
  const { blocks, each } = blocksOf(now.length, MOST_BLOCKS);
  const columns = Math.max(LEAST_COLUMNS, blocks);
  const step = now[Math.min(at, now.length) - 1];

  return (
    <section className="replay" aria-label={`One average ${unitOf(finding)}`}>
      <Lane title="Now" steps={now} at={at} columns={columns} each={each} />
      <Lane title="With the fix" steps={fixed} at={at} columns={columns} each={each} />
      <div className="controls">
        <button type="button" className="play" onClick={toggle} aria-label={playing ? 'Pause' : 'Play the queries'}>
          <svg viewBox="0 0 16 16" width="16" height="16" aria-hidden="true">
            <path d={playing ? 'M4 3h3v10H4zM9 3h3v10H9z' : 'M4 2.500v11l9-5.500z'} fill="currentColor" />
          </svg>
        </button>
        <input
          type="range" min={0} max={now.length} value={at} onChange={e => seek(Number(e.target.value))}
          aria-label="Query" aria-valuetext={`${at} of ${now.length}`}
        />
      </div>
      <p className="step">
        {step ? <>Query {number(at)}: <code>{step.label}</code></> : 'The request starts'}
      </p>
      <p className="note">
        One average {unitOf(finding)}. It shows the order and number of queries, not how long each takes.
        {each > 1 ? ` Each block is ${number(each)} queries.` : ''}
      </p>
    </section>
  );
}

function Lane({ title, steps, at, columns, each }: { title: string; steps: Step[]; at: number; columns: number; each: number }) {
  const own = Math.ceil(steps.length / each);
  return (
    <div className="lane">
      <p><b>{title}</b> <span>{count(steps.length, 'query', 'queries')}</span></p>
      <div className="blocks" style={{ gridTemplateColumns: `repeat(${columns}, minmax(0, 1fr))` }} aria-hidden="true">
        {Array.from({ length: own }, (_, i) => {
          const step = steps[Math.min(steps.length - 1, i * each + each - 1)]!;
          return <i key={i} className={`${step.extra ? 'extra' : 'needed'} ${i * each < at ? 'ran' : ''}`} />;
        })}
      </div>
    </div>
  );
}
