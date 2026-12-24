import { Code } from './Code';
import { fixOf, verdictOf, type Attempt, type Proof } from './report';
import { count } from './text';

/** What happened when the application answered the same request again with each fix switched on. */
export function Measured({ proof }: { proof: Proof }) {
  const best = proof.attempts.find(a => a.best);
  const others = proof.attempts.filter(a => !a.best);
  return (
    <section>
      <h3>Measured on a real request</h3>
      {best ? (
        <>
          <p>
            <b>{count(proof.queries ?? 0, 'query', 'queries')}</b> now, <b>{best.queries}</b> with this
            change. {verdictOf(best, proof)}.
          </p>
          {best.changes.map(change => <Change key={change} change={change} />)}
        </>
      ) : (
        <p>{proof.problem ? `Nothing proven: ${proof.problem}.` : 'None of the fixes tried is a fix here.'}</p>
      )}
      {proof.careful.map(text => <p key={text} className="note">Careful: {text}.</p>)}
      {others.length > 0 ? (
        <details>
          <summary>{count(others.length, 'other attempt')}</summary>
          <ul className="attempts">
            {others.map(a => <Other key={a.changes.join()} attempt={a} proof={proof} />)}
          </ul>
        </details>
      ) : null}
      {proof.notTried.length > 0 ? <p className="note">Not tried: {proof.notTried.join('; ')}.</p> : null}
    </section>
  );
}

function Change({ change }: { change: string }) {
  const { code, text } = fixOf(change);
  return <><p className="change">{text}</p>{code ? <Code text={code} /> : null}</>;
}

function Other({ attempt, proof }: { attempt: Attempt; proof: Proof }) {
  return (
    <li className={attempt.rejected ? 'rejected' : undefined}>
      <b>{attempt.queries === null ? 'Failed' : count(attempt.queries, 'query', 'queries')}</b>
      <span>{attempt.changes.map((c, i) => <span key={c}>{i > 0 ? ' and ' : ''}<code>{c}</code></span>)}</span>
      <span className="verdict">{verdictOf(attempt, proof)}</span>
    </li>
  );
}
