import { useEffect, useState, type ReactNode } from 'react';
import { Replay } from './Replay';
import { fixOf, type Finding } from './report';
import { count, nameOf, number, place, unitOf } from './text';

interface Props {
  finding: Finding;
  tried: boolean;
  playAtOnce: boolean;
  onTry: () => void;
  /** What remains of all queries with this fix in, as text. */
  leaves: string;
  /** Other findings that this fix helps too. */
  covers: Finding[];
}

export function Detail({ finding: f, tried, playAtOnce, onTry, leaves, covers }: Props) {
  const fix = fixOf(f.suggestion);
  return (
    <article aria-label={nameOf(f)}>
      <h2>{sentence(f)}</h2>
      <Replay finding={f} playAtOnce={playAtOnce} />

      <h3>Fix</h3>
      <p>{fix.text}</p>
      {fix.code ? <Code text={fix.code} /> : null}
      <label className="try">
        <input type="checkbox" role="switch" checked={tried} onChange={onTry} />
        <span>Try this fix: <b>{leaves}</b> left</span>
      </label>
      {covers.length > 0 ? (
        <p className="covers">
          The same change also helps {covers.map(o => `${nameOf(o)} in ${place(o.endpoint)}`).slice(0, 4).join(', ')}
          {covers.length > 4 ? ` and ${count(covers.length - 4, 'more place')}` : ''}.
        </p>
      ) : null}

      <h3>Where</h3>
      <dl>
        <dt>Called from</dt>
        <dd><code>{f.calledFrom}</code></dd>
        <dt>Repository</dt>
        <dd><code>{f.repositoryMethod}</code></dd>
        <dt>Endpoint</dt>
        <dd>{f.endpoint === 'none' ? place(f.endpoint) : <code>{f.endpoint}</code>}</dd>
        <dt>Seen in</dt>
        <dd>{number(f.affectedCalls)} of {number(f.calls)} {unitOf(f)}s</dd>
      </dl>
    </article>
  );
}

function sentence(f: Finding): ReactNode {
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

function Code({ text }: { text: string }) {
  const [copied, setCopied] = useState(false);
  useEffect(() => {
    if (copied) {
      const timer = setTimeout(() => setCopied(false), 1500);
      return () => clearTimeout(timer);
    }
  }, [copied]);
  const copy = () => navigator.clipboard.writeText(text).then(() => setCopied(true), () => {
    // Not allowed to use the clipboard. The text can still be selected.
  });
  return (
    <div className="code">
      <code>{text}</code>
      {/* Browsers have no clipboard outside localhost and https. */}
      {navigator.clipboard ? (
        <button type="button" onClick={copy}><span aria-live="polite">{copied ? 'Copied' : 'Copy'}</span></button>
      ) : null}
    </div>
  );
}
