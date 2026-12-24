export type Kind = 'LAZY_ASSOCIATION' | 'EAGER_ASSOCIATION' | 'SAME_QUERY' | 'QUERY_PER_VALUE' | 'REPEATED_SQL';

export interface Finding {
  kind: Kind;
  repositoryMethod: string;
  calledFrom: string;
  endpoint: string;
  association: string | null;
  calls: number;
  affectedCalls: number;
  extraQueries: number;
  avoidableQueries: number;
  suggestion: string;
}

/** What one request did with these changes switched on. */
export interface Attempt {
  changes: string[];
  queries: number | null;
  best: boolean;
  rejected: string | null;
}

/** One request, replayed as it is and with each fix. */
export interface Proof {
  endpoint: string;
  queries: number | null;
  attempts: Attempt[];
  notTried: string[];
  careful: string[];
  responseVaries: boolean;
  problem: string | null;
}

export interface Report {
  /** Its base package. Applications on one address share this page's storage. */
  application: string;
  mode: string;
  /** Milliseconds; a new value means that the application was restarted. */
  startedAt: number;
  findings: Finding[];
  /** What ran at all, with or without a finding. */
  seen: { endpoint: string; calledFrom: string; times: number }[];
  /** Missing in reports saved by a page of version 0.3. */
  proofs?: Proof[];
}

export const proofFor = (report: Report, f: Finding) => report.proofs?.find(p => p.endpoint === f.endpoint);

const upperFirst = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);

export function verdictOf(attempt: Attempt, proof: Proof): string {
  if (attempt.rejected !== null) {
    return upperFirst(attempt.rejected);
  }
  return proof.responseVaries ? 'Response not compared' : 'Same response';
}

export interface Group {
  endpoint: string;
  avoidable: number;
  findings: Finding[];
}

export const withoutLine = (calledFrom: string) => calledFrom.replace(/:-?\d+$/, '');

/** The same problem in two runs. Its line may have moved in between. */
export const keyOf = (f: Finding) =>
  [f.association ?? 'repeated', f.repositoryMethod, withoutLine(f.calledFrom), f.endpoint].join('|');

/** One finding of one run: two loops in the same method differ only in their line. */
export const idOf = (f: Finding) => `${keyOf(f)}|${f.calledFrom}`;

export const perCall = (f: Finding) => f.extraQueries / f.affectedCalls;

export function byEndpoint(findings: Finding[]): Group[] {
  const groups = new Map<string, Group>();
  for (const f of findings) {
    const group = groups.get(f.endpoint) ?? { endpoint: f.endpoint, avoidable: 0, findings: [] };
    group.avoidable += f.avoidableQueries;
    group.findings.push(f);
    groups.set(f.endpoint, group);
  }
  return [...groups.values()].sort((a, b) => b.avoidable - a.avoidable);
}

export interface Gone {
  finding: Finding;
  /** How often its endpoint (or, outside a request, its method) ran since. 0: nothing can be said yet. */
  times: number;
}

/** Other modes don't record what ran without a finding, so nothing can be said about what is missing. */
export const comparable = (report: Report) => report.mode === 'OBSERVE';

/** Findings of the run before that are missing now. */
export function gone(previous: Report, current: Report): Gone[] {
  const still = new Set(current.findings.map(keyOf));
  return previous.findings.filter(f => !still.has(keyOf(f))).map(finding => ({
    finding,
    times: Math.max(0, ...current.seen
      .filter(s => s.endpoint === finding.endpoint
        && (finding.endpoint !== 'none' || s.calledFrom === withoutLine(finding.calledFrom)))
      .map(s => s.times)),
  }));
}

/** How many places had an N+1 in one run, and how many of the run before it has not reached yet. */
export interface Run {
  startedAt: number;
  found: number;
  unchecked: number;
}

export interface Memory {
  previous?: Report;
  current?: Report;
  history?: Run[];
}

const MOST_RUNS = 8;

function withRun(memory: Memory, latest: Report): Memory {
  const unchecked = memory.previous ? gone(memory.previous, latest).filter(g => g.times === 0).length : 0;
  const before = (memory.history ?? []).filter(run => run.startedAt !== latest.startedAt);
  const run = { startedAt: latest.startedAt, found: latest.findings.length, unchecked };
  return { ...memory, current: latest, history: [...before, run].slice(-MOST_RUNS) };
}

export function remember(memory: Memory, latest: Report): Memory {
  const { current, previous } = memory;
  if (current && current.application !== latest.application) {
    return withRun({}, latest);
  }
  if (!current || current.startedAt === latest.startedAt) {
    return withRun(memory, latest);
  }
  // Fixing goes one restart at a time, so what the last run never got to stays on the list.
  const unchecked = previous ? gone(previous, current).filter(g => g.times === 0).map(g => g.finding) : [];
  return withRun({ ...memory, previous: { ...current, findings: [...current.findings, ...unchecked] } }, latest);
}

export interface Fix {
  code: string | null;
  text: string;
}

/** Splits the starter's advice into what to type and where it goes. */
export function fixOf(suggestion: string): Fix {
  const graph = /^(@EntityGraph\(.*?\)) on (.*)$/.exec(suggestion);
  if (graph) {
    return { code: graph[1]!, text: `Add this to ${graph[2]}` };
  }
  const batch = /^set (\S+default_batch_fetch_size)\s*(.*)$/.exec(suggestion);
  if (batch) {
    return { code: `${batch[1]}=16`, text: `Add this setting ${batch[2]}`.trim() };
  }
  if (/^spring\.\S+=\S+$/.test(suggestion)) {
    return { code: suggestion, text: 'Add this setting' };
  }
  return { code: null, text: upperFirst(suggestion) };
}
