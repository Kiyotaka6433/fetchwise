import { useState } from 'react';
import { Detail } from './Detail';
import { byEndpoint, comparable, gone, idOf, type Finding, type Gone } from './report';
import { useReport } from './useReport';

export const number = (n: number) => n.toLocaleString('en');
export const outsideRequest = 'Outside a request';
const place = (endpoint: string) => (endpoint === 'none' ? outsideRequest : endpoint);
export const nameOf = (f: Finding) => f.association ?? f.repositoryMethod;

export function App() {
  const { current, previous, online } = useReport();
  const [chosen, setChosen] = useState<string | null>(null);

  if (!current) {
    return (
      <Frame status={online}>
        <p className="notice">{online === false ? 'Your application isn’t answering. Is it running?' : 'Loading…'}</p>
      </Frame>
    );
  }
  const choose = (f: Finding) => {
    setChosen(idOf(f));
    // On a narrow screen the details are below the list.
    requestAnimationFrame(() => document.querySelector('article')?.scrollIntoView({ block: 'nearest' }));
  };
  const groups = byEndpoint(current.findings);
  const missing = previous && comparable(current) ? gone(previous, current) : [];
  const ordered = groups.flatMap(g => g.findings);
  const selected = ordered.find(f => idOf(f) === chosen) ?? ordered[0];
  const most = Math.max(1, ...ordered.map(f => f.avoidableQueries));
  const avoidable = groups.reduce((sum, g) => sum + g.avoidable, 0);

  return (
    <Frame status={online}>
      {!comparable(current) && (
        <p className="notice">
          This list is only complete with <code>fetchwise.mode=OBSERVE</code>. Your application runs in{' '}
          <code>{current.mode}</code> mode.
        </p>
      )}
      {selected ? (
        <>
          <h1>
            {number(avoidable)} {avoidable === 1 ? 'query' : 'queries'} your application didn’t need
          </h1>
          <p className="since">
            {ordered.length} {ordered.length === 1 ? 'place' : 'places'}, since it started at{' '}
            {new Date(current.startedAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
          </p>
          <div className="columns">
            <nav aria-label="N+1 queries by endpoint">
              <p className="columnhead" aria-hidden="true">Queries not needed</p>
              {groups.map(g => (
                <section key={g.endpoint}>
                  <h2>{place(g.endpoint)}</h2>
                  <ul>
                    {g.findings.map(f => (
                      <li key={idOf(f)}>
                        <button type="button" aria-current={f === selected} onClick={() => choose(f)}>
                          <span className="name">{nameOf(f)}</span>
                          <span className="count">
                            {number(f.avoidableQueries)}<span className="unseen"> queries not needed</span>
                          </span>
                          <span className="bar" style={{ width: `${(100 * f.avoidableQueries) / most}%` }} />
                        </button>
                      </li>
                    ))}
                  </ul>
                </section>
              ))}
            </nav>
            <Detail key={idOf(selected)} finding={selected} />
          </div>
        </>
      ) : (
        <>
          <h1>No N+1 queries so far</h1>
          <p className="since">
            {current.seen.length === 0
              ? 'Use your application, and this page fills by itself.'
              : `${current.seen.length} ${current.seen.length === 1 ? 'method has' : 'methods have'} read from the database since it started.`}
          </p>
        </>
      )}
      {missing.length > 0 && <Before missing={missing} />}
    </Frame>
  );
}

function Frame({ status, children }: { status: boolean | null; children: React.ReactNode }) {
  return (
    <>
      <header>
        <span className="brand">fetchwise</span>
        <span role="status" className={status === false ? 'status lost' : 'status'}>
          {status === null ? 'Connecting' : status ? 'Live' : 'Not answering, showing the last report'}
        </span>
      </header>
      <main>{children}</main>
    </>
  );
}

/** What the run before had and this one doesn't. Never says "fixed": it can only say what ran. */
function Before({ missing }: { missing: Gone[] }) {
  return (
    <section className="before">
      <h2>Found in the last run, not in this one</h2>
      <ul>
        {missing.map(({ finding, times }) => (
          <li key={idOf(finding)} className={times > 0 ? 'clean' : ''}>
            <span className="name">{nameOf(finding)}</span>
            <span className="where">{place(finding.endpoint)}</span>
            <span>{times === 0 ? 'Not used yet in this run' : `No extra queries in ${number(times)} ${finding.endpoint === 'none' ? 'transaction' : 'request'}${times === 1 ? '' : 's'}`}</span>
          </li>
        ))}
      </ul>
    </section>
  );
}
