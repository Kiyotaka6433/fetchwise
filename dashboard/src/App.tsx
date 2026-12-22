import { useCallback, useDeferredValue, useMemo, useReducer, useState, type ReactNode } from 'react';
import { Detail } from './Detail';
import { List, Toolbar } from './Finder';
import { useCount } from './hooks';
import { LastRun } from './LastRun';
import { comparable, idOf, type Finding, type Report } from './report';
import { Skyline } from './Skyline';
import { count, number, timeOf } from './text';
import { useReport } from './useReport';
import { arrange, left, type View } from './view';

const NOTHING: Finding[] = [];
const NO_RUNS: never[] = [];
const narrow = matchMedia('(max-width: 800px)');

export function App() {
  const { current, previous, history = NO_RUNS, online } = useReport();
  if (!current) {
    return (
      <Hero online={online}>
        <h1>{online === false ? 'Your application isn’t answering' : 'Connecting to your application'}</h1>
        <p className="since">{online === false ? 'Start it, and this page goes on by itself.' : 'One moment.'}</p>
      </Hero>
    );
  }
  return (
    <>
      {current.findings.length > 0
        ? <Findings current={current} online={online} />
        : <Clean current={current} online={online} />}
      {previous && previous.findings.length > 0 && comparable(current)
        ? <LastRun previous={previous} current={current} history={history} />
        : null}
    </>
  );
}

function Findings({ current, online }: { current: Report; online: boolean | null }) {
  const [view, change] = useReducer(
    (before: View, part: Partial<View>): View => ({ ...before, ...part }), { text: '', kind: 'all', sort: 'queries' });
  const [chosen, setChosen] = useState<string | null>(null);
  const [pointed, setPointed] = useState<string | null>(null);
  const [tried, setTried] = useState<ReadonlySet<string>>(() => new Set());

  const findings = current.findings ?? NOTHING;
  // Typing stays quick while a long list catches up.
  const wanted = useDeferredValue(view);
  const all = useMemo(() => arrange(findings, { text: '', kind: 'all', sort: wanted.sort }).flatMap(g => g.findings), [findings, wanted.sort]);
  const groups = useMemo(() => arrange(findings, wanted), [findings, wanted]);
  const shown = useMemo(() => groups.flatMap(g => g.findings), [groups]);
  const visible = useMemo(() => new Set(shown.map(idOf)), [shown]);
  const most = useMemo(() => Math.max(1, ...findings.map(f => f.avoidableQueries)), [findings]);

  const selected = shown.find(f => idOf(f) === chosen) ?? shown[0];
  const selectedId = selected ? idOf(selected) : null;
  const total = left(findings, new Set());
  const triedNow = findings.filter(f => tried.has(idOf(f))).length;
  const withThis = left(findings, new Set(selectedId ? [...tried, selectedId] : tried));
  const remaining = useCount(left(findings, tried));

  const choose = useCallback((id: string) => {
    setChosen(id);
    // On a narrow screen the details are below the list.
    if (narrow.matches) {
      requestAnimationFrame(() => document.querySelector('article')?.scrollIntoView({ block: 'start' }));
    }
  }, []);
  const chooseTower = useCallback((id: string) => {
    change({ text: '', kind: 'all' });
    choose(id);
  }, [choose]);
  const toggle = (id: string) => setTried(before => {
    const after = new Set(before);
    if (!after.delete(id)) {
      after.add(id);
    }
    return after;
  });

  return (
    <>
      <Hero online={online}>
        {comparable(current) ? null : (
          <p className="notice">
            This list is only complete with <code>fetchwise.mode=OBSERVE</code>. Your application runs
            in <code>{current.mode}</code> mode.
          </p>
        )}
        <div className="headline">
          <div>
            <h1>
              <span className="big">{number(remaining)}</span>{' '}
              <span>
                {triedNow === 0
                  ? `${total === 1 ? 'query' : 'queries'} your application didn’t need`
                  : `of ${number(total)} left with ${count(triedNow, 'fix', 'fixes')}`}
              </span>
            </h1>
            <p className="since">In {count(findings.length, 'place')}, since it started at {timeOf(current.startedAt)}</p>
          </div>
          <button
            type="button" className="tryall"
            onClick={() => setTried(triedNow === findings.length ? new Set() : new Set(findings.map(idOf)))}
          >
            {triedNow === findings.length ? 'Show it as it is' : 'Try all fixes'}
          </button>
        </div>
        <Skyline
          findings={all} visible={visible} tried={tried} selected={selectedId} pointed={pointed}
          onPoint={setPointed} onChoose={chooseTower}
        />
      </Hero>
      <main>
        <Toolbar view={view} onChange={change} />
        {selected ? (
          <div className="columns">
            <List
              groups={groups} most={most} tried={tried} selected={selectedId} pointed={pointed}
              onPoint={setPointed} onChoose={choose}
            />
            <Detail
              key={selectedId} finding={selected} tried={tried.has(selectedId!)} playAtOnce={selectedId === chosen}
              onTry={() => toggle(selectedId!)} leaves={`${number(withThis)} of ${number(total)}`}
            />
          </div>
        ) : (
          <p className="nomatch">
            Nothing matches.{' '}
            <button type="button" onClick={() => change({ text: '', kind: 'all' })}>Show everything</button>
          </p>
        )}
      </main>
    </>
  );
}

function Clean({ current, online }: { current: Report; online: boolean | null }) {
  return (
    <Hero online={online}>
      <h1>No N+1 queries so far</h1>
      <p className="since">
        {current.seen.length === 0
          ? 'Use your application, and this page fills by itself.'
          : `${count(current.seen.length, 'method has', 'methods have')} read from the database since it started at ${timeOf(current.startedAt)}.`}
      </p>
    </Hero>
  );
}

function Hero({ online, children }: { online: boolean | null; children: ReactNode }) {
  return (
    <header>
      <div className="top">
        <span className="brand">fetchwise</span>
        <span role="status" className={online === false ? 'status lost' : online ? 'status live' : 'status'}>
          {online === null ? 'Connecting' : online ? 'Live' : 'Not answering, showing the last report'}
        </span>
      </div>
      {children}
    </header>
  );
}
