import { memo } from 'react';
import { idOf, type Report, type Run } from './report';
import { count, nameOf, place, timeOf } from './text';
import { outcomes, type Outcome } from './view';

/** What became of the findings of the run before. Never says "fixed": it can only say what ran. */
export const LastRun = memo(function LastRun({ previous, current, history }: { previous: Report; current: Report; history: Run[] }) {
  const all = outcomes(previous, current);
  const clean = all.filter(o => o.state === 'clean').length;
  const most = Math.max(1, ...history.map(run => run.found + run.unchecked));
  return (
    <section className="lastrun">
      <div>
        <h2>Since the last run</h2>
        <p>{clean} of {count(all.length, 'place')} ran again without extra queries.</p>
        <ol className="runs" aria-label="Places with extra queries, by run">
          {history.map(run => (
            <li key={run.startedAt}>
              <span className="found">{run.found}</span>
              {run.unchecked > 0 ? <i className="unchecked" style={{ height: (110 * run.unchecked) / most }} /> : null}
              <i style={{ height: (110 * run.found) / most }} />
              <time>{timeOf(run.startedAt)}</time>
              {run.unchecked > 0 ? <span className="unseen">{run.unchecked} not used yet</span> : null}
            </li>
          ))}
        </ol>
        <p className="key"><span className="wasted">Places with extra queries</span><span className="unchecked">Not used yet</span></p>
      </div>
      <ul className="outcomes">
        {all.map(o => (
          <li key={idOf(o.finding)} className={o.state}>
            <span className="name">{nameOf(o.finding)}</span>
            <span className="where">{place(o.finding.endpoint)}</span>
            <span className="state">{said(o)}</span>
          </li>
        ))}
      </ul>
    </section>
  );
});

function said({ finding, state, times }: Outcome): string {
  switch (state) {
    case 'still':
      return 'Still there';
    case 'unused':
      return 'Not used yet in this run';
    case 'clean':
      return `No extra queries in ${count(times, finding.endpoint === 'none' ? 'transaction' : 'request')}`;
  }
}
