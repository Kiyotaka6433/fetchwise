import { memo, useEffect, useRef, type KeyboardEvent } from 'react';
import { idOf, type Finding, type Group } from './report';
import { nameOf, number, place } from './text';
import { leftOf, type KindFilter, type Sort, type View } from './view';

const KINDS: [KindFilter, string][] = [['all', 'All'], ['association', 'Associations'], ['repeated', 'Repeated queries']];
const SORTS: [Sort, string][] = [['queries', 'Most queries'], ['each', 'Most per request'], ['name', 'Endpoint']];

export function Toolbar({ view, onChange }: { view: View; onChange: (change: Partial<View>) => void }) {
  const search = useRef<HTMLInputElement>(null);
  useEffect(() => {
    const onKey = (e: globalThis.KeyboardEvent) => {
      const typing = e.target instanceof HTMLInputElement || e.target instanceof HTMLSelectElement;
      if (e.key === '/' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey) {
        e.preventDefault();
        search.current?.focus();
      }
    };
    addEventListener('keydown', onKey);
    return () => removeEventListener('keydown', onKey);
  }, []);

  return (
    <div className="toolbar" role="search">
      <label className="search">
        <span className="unseen">Search endpoints, entities and methods</span>
        <input
          ref={search} type="search" placeholder="Search endpoints, entities, methods" value={view.text}
          onChange={e => onChange({ text: e.target.value })}
          onKeyDown={e => { if (e.key === 'Escape') onChange({ text: '' }); }}
        />
        <kbd aria-hidden="true">/</kbd>
      </label>
      <fieldset className="kinds">
        <legend className="unseen">Kind</legend>
        {KINDS.map(([kind, label]) => (
          <label key={kind}>
            <input type="radio" name="kind" checked={view.kind === kind} onChange={() => onChange({ kind })} />
            <span>{label}</span>
          </label>
        ))}
      </fieldset>
      <label className="sort">
        Sort by
        <select value={view.sort} onChange={e => onChange({ sort: e.target.value as Sort })}>
          {SORTS.map(([sort, label]) => <option key={sort} value={sort}>{label}</option>)}
        </select>
      </label>
    </div>
  );
}

interface ListProps {
  groups: Group[];
  most: number;
  tried: ReadonlySet<string>;
  selected: string | null;
  pointed: string | null;
  onPoint: (id: string | null) => void;
  onChoose: (id: string) => void;
}

export function List({ groups, most, tried, selected, pointed, onPoint, onChoose }: ListProps) {
  // Up and down walk through the list, across the endpoints.
  const onKeyDown = (e: KeyboardEvent<HTMLElement>) => {
    const by = e.key === 'ArrowDown' ? 1 : e.key === 'ArrowUp' ? -1 : 0;
    const rows = [...e.currentTarget.querySelectorAll('button')];
    const next = by === 0 ? undefined : rows[rows.indexOf(e.target as HTMLButtonElement) + by];
    if (by !== 0) {
      e.preventDefault();
    }
    next?.focus();
    next?.click();
  };
  return (
    <nav aria-label="N+1 queries by endpoint" onKeyDown={onKeyDown} onPointerLeave={() => onPoint(null)}>
      {groups.map(g => (
        <section key={g.endpoint}>
          <h3>{place(g.endpoint)}</h3>
          <ul>
            {g.findings.map(f => {
              const id = idOf(f);
              return (
                <Row
                  key={id} id={id} finding={f} most={most} left={leftOf(f, tried)}
                  selected={id === selected} pointed={id === pointed} onPoint={onPoint} onChoose={onChoose}
                />
              );
            })}
          </ul>
        </section>
      ))}
    </nav>
  );
}

interface RowProps {
  id: string;
  finding: Finding;
  most: number;
  /** Queries not needed with the fixes that are tried. */
  left: number;
  selected: boolean;
  pointed: boolean;
  onPoint: (id: string | null) => void;
  onChoose: (id: string) => void;
}

const Row = memo(function Row({ id, finding, most, left, selected, pointed, onPoint, onChoose }: RowProps) {
  return (
    <li>
      <button
        type="button" aria-current={selected} className={pointed ? 'pointed' : ''}
        onPointerEnter={() => onPoint(id)} onClick={() => onChoose(id)}
      >
        <span className="name">{nameOf(finding)}</span>
        <span className="count">
          {left < finding.avoidableQueries ? <s>{number(finding.avoidableQueries)}</s> : null}
          {number(left)}<span className="unseen"> queries not needed</span>
        </span>
        <span className="bar"><i style={{ transform: `scaleX(${left / most})` }} /></span>
      </button>
    </li>
  );
});
