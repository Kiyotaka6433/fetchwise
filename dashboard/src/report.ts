export type Kind = 'LAZY_ASSOCIATION' | 'EAGER_ASSOCIATION' | 'SAME_QUERY' | 'QUERY_PER_VALUE';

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

export interface Report {
  mode: string;
  /** Milliseconds; a new value means that the application was restarted. */
  startedAt: number;
  findings: Finding[];
  /** What ran at all, with or without a finding. */
  seen: { endpoint: string; calledFrom: string; times: number }[];
}

export interface Group {
  endpoint: string;
  avoidable: number;
  findings: Finding[];
}

const withoutLine = (calledFrom: string) => calledFrom.replace(/:-?\d+$/, '');

/** The same problem in two runs. Its line may have moved in between. */
export const keyOf = (f: Finding) =>
  [f.association ?? 'repeated', f.repositoryMethod, withoutLine(f.calledFrom), f.endpoint].join('|');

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

export interface Memory {
  previous?: Report;
  current?: Report;
}

export function remember(memory: Memory, latest: Report): Memory {
  const { current, previous } = memory;
  if (!current || current.startedAt === latest.startedAt) {
    return { ...memory, current: latest };
  }
  const empty = current.findings.length === 0 && current.seen.length === 0;
  return { previous: empty ? previous : current, current: latest };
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
  return { code: null, text: suggestion.charAt(0).toUpperCase() + suggestion.slice(1) };
}
