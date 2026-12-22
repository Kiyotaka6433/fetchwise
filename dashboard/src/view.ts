import { byEndpoint, gone, idOf, keyOf, perCall, withoutLine, type Finding, type Group, type Report } from './report';

export type KindFilter = 'all' | 'association' | 'repeated';
export type Sort = 'queries' | 'each' | 'name';

export interface View {
  text: string;
  kind: KindFilter;
  sort: Sort;
}

/** The list as the reader asked for it, grouped by endpoint. */
export function arrange(findings: Finding[], { text, kind, sort }: View): Group[] {
  const words = text.toLowerCase().split(/\s+/).filter(Boolean);
  const wanted = findings.filter(f => {
    if (kind !== 'all' && (kind === 'association') !== (f.association !== null)) {
      return false;
    }
    if (words.length === 0) {
      return true;
    }
    const all = `${f.endpoint} ${f.association ?? ''} ${f.repositoryMethod} ${f.calledFrom}`.toLowerCase();
    return words.every(word => all.includes(word));
  });
  const groups = byEndpoint(wanted);
  if (sort === 'name') {
    return groups.toSorted((a, b) => a.endpoint.localeCompare(b.endpoint));
  }
  if (sort === 'each') {
    const worst = new Map(groups.map(g => [g, Math.max(...g.findings.map(perCall))]));
    return groups.toSorted((a, b) => worst.get(b)! - worst.get(a)!)
      .map(g => ({ ...g, findings: g.findings.toSorted((a, b) => perCall(b) - perCall(a)) }));
  }
  return groups;
}

export interface Step {
  label: string;
  /** Not needed once the fix is in. */
  extra: boolean;
}

const BATCH = 16;

/** The queries of one average request, as they are and with the suggested fix. */
export function replayOf(f: Finding): { now: Step[]; fixed: Step[] } {
  const each = Math.max(1, Math.round(perCall(f)));
  const call: Step = { label: f.repositoryMethod, extra: false };
  if (f.association === null) {
    return {
      now: Array.from({ length: each }, (_, i) => ({ ...call, extra: i > 0 })),
      fixed: [call],
    };
  }
  // As in the report's own count: loading the association takes one query, or one for each batch.
  const needed = isGraph(f) ? 1 : batchesOf(each);
  const now = [call, ...Array.from({ length: each }, (_, i) => ({ label: f.association!, extra: i >= needed }))];
  if (isGraph(f)) {
    return { now, fixed: [{ label: `${f.repositoryMethod} with ${f.association}`, extra: false }] };
  }
  const batches = Array.from({ length: needed }, (_, i) => Math.min(BATCH, each - i * BATCH));
  return { now, fixed: [call, ...batches.map(n => ({ label: `${f.association}, ${n} at once`, extra: false }))] };
}

export interface Outcome {
  finding: Finding;
  state: 'still' | 'unused' | 'clean';
  times: number;
}

/** What became of each finding of the last run: what needs work first, what is clean last. */
export function outcomes(previous: Report, current: Report): Outcome[] {
  const missing = new Map(gone(previous, current).map(g => [g.finding, g.times]));
  const rank = { still: 0, unused: 1, clean: 2 };
  return previous.findings.map((finding): Outcome => {
    const times = missing.get(finding);
    return times === undefined
      ? { finding, state: 'still', times: 0 }
      : { finding, state: times > 0 ? 'clean' : 'unused', times };
  }).toSorted((a, b) => rank[a.state] - rank[b.state] || keyOf(a.finding).localeCompare(keyOf(b.finding)));
}

/** Queries per line, so that each line of the skyline gets at least five pixels. */
export function scaleOf(queries: number, width: number): number {
  const least = queries / Math.max(1, width / 5);
  if (width === 0 || least <= 1) {
    return 1;
  }
  const power = 10 ** Math.floor(Math.log10(least));
  return [1, 2, 5, 10].map(n => n * power).find(n => n >= least)!;
}

const BATCH_SIZE = 'batch size';
const isGraph = (f: Finding) => f.suggestion.startsWith('@EntityGraph');
const batchesOf = (queries: number) => Math.ceil(queries / BATCH);

/** The change a finding asks for. One change can fix several findings, so these are tried, not findings. */
export function changeOf(f: Finding): string {
  if (f.association !== null && !isGraph(f)) {
    return BATCH_SIZE;
  }
  // The report has no parameter types, so another caller may mean another method of the same name.
  return isGraph(f) ? `${f.suggestion}|${withoutLine(f.calledFrom)}` : idOf(f);
}

/** Queries not needed that one finding still has with these changes made. */
export function leftOf(f: Finding, tried: ReadonlySet<string>): number {
  const change = changeOf(f);
  if (change !== BATCH_SIZE && tried.has(change)) {
    return 0;
  }
  // It is one setting for the whole application, and works for every lazy association.
  if (tried.has(BATCH_SIZE) && (change === BATCH_SIZE || f.kind === 'LAZY_ASSOCIATION')) {
    return Math.min(f.avoidableQueries, f.affectedCalls * (batchesOf(Math.round(perCall(f))) - 1));
  }
  return f.avoidableQueries;
}

export const left = (findings: Finding[], tried: ReadonlySet<string>) =>
  findings.reduce((sum, f) => sum + leftOf(f, tried), 0);

/** The other findings that the change for this one helps too. */
export function coveredBy(f: Finding, findings: Finding[]): Finding[] {
  const tried = new Set([changeOf(f)]);
  return findings.filter(other => other !== f && leftOf(other, tried) < other.avoidableQueries);
}

/** A finding whose change, on top of those tried, leaves the fewest queries. */
export function bestOf(findings: Finding[], tried: ReadonlySet<string>): Finding | undefined {
  let best: Finding | undefined;
  let fewest = left(findings, tried);
  for (const f of findings) {
    const then = left(findings, new Set([...tried, changeOf(f)]));
    if (then < fewest) {
      best = f;
      fewest = then;
    }
  }
  return best;
}

/** At most this many findings, those with the most queries, in the order they came. */
export function fitting(findings: Finding[], most: number): Finding[] {
  if (findings.length <= most) {
    return findings;
  }
  const kept = new Set(findings.toSorted((a, b) => b.extraQueries - a.extraQueries).slice(0, most));
  return findings.filter(f => kept.has(f));
}

export function blocksOf(queries: number, most: number): { blocks: number; each: number } {
  const each = scaleOf(queries, most * 5);
  return { blocks: Math.ceil(queries / each), each };
}
