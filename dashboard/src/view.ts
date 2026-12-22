import { byEndpoint, fixOf, gone, idOf, keyOf, perCall, type Finding, type Group, type Report } from './report';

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
  const now = [call, ...Array.from({ length: each }, () => ({ label: f.association!, extra: true }))];
  if (fixOf(f.suggestion).code?.startsWith('@EntityGraph')) {
    return { now, fixed: [{ label: `${f.repositoryMethod} with ${f.association}`, extra: false }] };
  }
  const batches = Array.from({ length: Math.ceil(each / BATCH) }, (_, i) => Math.min(BATCH, each - i * BATCH));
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

/** Queries not needed that remain when the fixes with these ids are in. */
export const left = (findings: Finding[], tried: ReadonlySet<string>) =>
  findings.reduce((sum, f) => (tried.has(idOf(f)) ? sum : sum + f.avoidableQueries), 0);

export function blocksOf(queries: number, most: number): { blocks: number; each: number } {
  const each = scaleOf(queries, most * 5);
  return { blocks: Math.ceil(queries / each), each };
}
