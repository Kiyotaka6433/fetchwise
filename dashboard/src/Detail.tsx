import { useState } from 'react';
import { nameOf, number, outsideRequest } from './App';
import { fixOf, perCall, type Finding } from './report';

/** More ticks than this can't be told apart. */
const MOST_TICKS = 240;

export function Detail({ finding: f }: { finding: Finding }) {
  const each = perCall(f);
  const unit = f.association ? 'call' : f.endpoint === 'none' ? 'transaction' : 'request';
  const fix = fixOf(f.suggestion);
  return (
    <article aria-label={nameOf(f)}>
      <h2>{sentence(f)}</h2>

      <dl className="ticks">
        <dt>Now, per {unit}</dt>
        <dd>
          <Ticks count={Math.round(each)} wasted />
          <span>{number(Math.round(each * 10) / 10)} queries on average</span>
        </dd>
        <dt>Enough</dt>
        <dd>
          <Ticks count={1} />
          <span>1 query</span>
        </dd>
      </dl>

      <h3>Fix</h3>
      <p>{fix.text}</p>
      {fix.code && <Code text={fix.code} />}

      <h3>Where</h3>
      <dl className="facts">
        <dt>Called from</dt>
        <dd><code>{f.calledFrom}</code></dd>
        <dt>Repository</dt>
        <dd><code>{f.repositoryMethod}</code></dd>
        <dt>Endpoint</dt>
        <dd>{f.endpoint === 'none' ? outsideRequest : <code>{f.endpoint}</code>}</dd>
        <dt>Seen in</dt>
        <dd>{number(f.affectedCalls)} of {number(f.calls)} {unit}s</dd>
      </dl>
    </article>
  );
}

function sentence(f: Finding): React.ReactNode {
  switch (f.kind) {
    case 'LAZY_ASSOCIATION':
      return <><code>{f.association}</code> is loaded one piece at a time</>;
    case 'EAGER_ASSOCIATION':
      return <><code>{f.association}</code> is EAGER and loaded one piece at a time</>;
    case 'SAME_QUERY':
      return <><code>{f.repositoryMethod}</code> runs again and again with the same values</>;
    case 'QUERY_PER_VALUE':
      return <><code>{f.repositoryMethod}</code> runs once for each value</>;
  }
}

/** One tick per query. */
function Ticks({ count, wasted = false }: { count: number; wasted?: boolean }) {
  const shown = Math.min(count, MOST_TICKS);
  return (
    <span className={wasted ? 'tickrow wasted' : 'tickrow'} aria-hidden="true">
      {Array.from({ length: shown }, (_, i) => <i key={i} />)}
      {count > shown && <b>and {number(count - shown)} more</b>}
    </span>
  );
}

function Code({ text }: { text: string }) {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(text);
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    } catch {
      // No clipboard outside localhost and https. The text can still be selected.
    }
  };
  return (
    <div className="code">
      <code>{text}</code>
      {navigator.clipboard && <button type="button" onClick={copy}><span aria-live="polite">{copied ? 'Copied' : 'Copy'}</span></button>}
    </div>
  );
}
