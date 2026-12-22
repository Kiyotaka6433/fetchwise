import { describe, expect, test } from 'vitest';
import { remember, type Finding, type Report } from './report';
import { arrange, bestOf, blocksOf, changeOf, coveredBy, fitting, left, leftOf, outcomes, replayOf, scaleOf } from './view';

const pets: Finding = {
  kind: 'LAZY_ASSOCIATION', repositoryMethod: 'OwnerRepository.findAll', calledFrom: 'OwnerController.list',
  endpoint: 'GET /owners', association: 'Owner.pets', calls: 2, affectedCalls: 2, extraQueries: 40,
  avoidableQueries: 38, suggestion: '@EntityGraph(attributePaths = "pets") on OwnerRepository.findAll',
};
const loop: Finding = {
  ...pets, kind: 'SAME_QUERY', repositoryMethod: 'TypeRepository.findAll', calledFrom: 'TypeFormatter.parse:53',
  endpoint: 'GET /pets/new', association: null, extraQueries: 12, avoidableQueries: 10, suggestion: 'cache it',
};
const report = (startedAt: number, findings: Finding[], seen: Report['seen'] = []): Report =>
  ({ application: 'shop', mode: 'OBSERVE', startedAt, findings, seen });

describe('replayOf', () => {
  test('an association: the call, then one query per piece; an entity graph leaves only the call', () => {
    const { now, fixed } = replayOf(pets);
    expect(now).toHaveLength(21);
    expect(now[0]).toEqual({ label: 'OwnerRepository.findAll', extra: false });
    expect(now[1]).toEqual({ label: 'Owner.pets', extra: false });
    expect(now.filter(s => s.extra)).toHaveLength(pets.avoidableQueries / pets.affectedCalls);
    expect(fixed).toEqual([{ label: 'OwnerRepository.findAll with Owner.pets', extra: false }]);
  });
  test('a batch size loads up to 16 pieces with one query', () => {
    const batch = { ...pets, suggestion: 'set spring.jpa.properties.hibernate.default_batch_fetch_size (why)' };
    expect(replayOf(batch).fixed.map(s => s.label)).toEqual(
      ['OwnerRepository.findAll', 'Owner.pets, 16 at once', 'Owner.pets, 4 at once']);
    expect(replayOf(batch).now.filter(s => !s.extra)).toHaveLength(3);
  });
  test('a loop: every query but the first is extra', () => {
    const { now, fixed } = replayOf(loop);
    expect(now.map(s => s.extra)).toEqual([false, true, true, true, true, true]);
    expect(fixed).toHaveLength(1);
  });
});

describe('arrange', () => {
  test('finds words in the endpoint, the association and the caller, in any order', () => {
    expect(arrange([pets, loop], { text: 'list PETS', kind: 'all', sort: 'queries' }).flatMap(g => g.findings)).toEqual([pets]);
    expect(arrange([pets, loop], { text: 'formatter', kind: 'all', sort: 'queries' }).flatMap(g => g.findings)).toEqual([loop]);
  });
  test('keeps one kind', () => {
    expect(arrange([pets, loop], { text: '', kind: 'repeated', sort: 'queries' }).flatMap(g => g.findings)).toEqual([loop]);
  });
  test('sorts by queries, by queries per request, or by name', () => {
    const order = (sort: 'queries' | 'each' | 'name') =>
      arrange([loop, pets], { text: '', kind: 'all', sort }).map(g => g.endpoint);
    expect(order('queries')).toEqual(['GET /owners', 'GET /pets/new']);
    expect(order('each')).toEqual(['GET /owners', 'GET /pets/new']);
    expect(arrange([{ ...pets, affectedCalls: 40 }, loop], { text: '', kind: 'all', sort: 'each' })[0]?.endpoint).toBe('GET /pets/new');
    expect(order('name')).toEqual(['GET /owners', 'GET /pets/new']);
  });
});

describe('outcomes', () => {
  test('says for each finding of the last run what became of it', () => {
    const seen = [{ endpoint: 'GET /owners', calledFrom: 'OwnerController.list', times: 3 }];
    const other = { ...pets, association: 'Owner.visits' };
    expect(outcomes(report(1, [pets, loop, other]), report(2, [other], seen))
      .map(o => [o.finding.association, o.state, o.times])).toEqual(
      [['Owner.visits', 'still', 0], [null, 'unused', 0], ['Owner.pets', 'clean', 3]]);
  });
});

describe('scaleOf', () => {
  test('one line per query while they fit, then a round number of queries per line', () => {
    expect(scaleOf(84, 600)).toBe(1);
    expect(scaleOf(5000, 600)).toBe(50);
    expect(scaleOf(0, 0)).toBe(1);
  });
});

describe('history', () => {
  test('counts the places of each run, and those it has not checked', () => {
    const first = remember({}, report(1, [pets, loop]));
    const second = remember(first, report(2, [loop]));
    expect(second.history).toEqual([
      { startedAt: 1, found: 2, unchecked: 0 }, { startedAt: 2, found: 1, unchecked: 1 }]);
    expect(remember(second, report(2, [pets, loop])).history?.at(-1)).toEqual({ startedAt: 2, found: 2, unchecked: 0 });
  });
  test('keeps the last eight runs', () => {
    let memory = {};
    for (let run = 1; run <= 10; run++) memory = remember(memory, report(run, [pets]));
    expect((memory as { history: unknown[] }).history).toHaveLength(8);
  });
});

describe('trying fixes', () => {
  // PetClinic, each page used three times. What is left was measured with each change really made.
  const lazy = (endpoint: string, calledFrom: string, association: string, calls: number, extraQueries: number, suggestion: string): Finding =>
    ({ ...pets, endpoint, calledFrom, association, calls, affectedCalls: calls, extraQueries, avoidableQueries: extraQueries - calls, suggestion });
  const owners = '@EntityGraph(attributePaths = "pets") on OwnerRepository.findByLastNameStartingWith';
  const vets = '@EntityGraph(attributePaths = "specialties") on VetRepository.findAll';
  const types = { ...loop, affectedCalls: 3, calls: 3, extraQueries: 18, avoidableQueries: 15 };
  const search = lazy('GET /owners?lastName', 'OwnerController.find', 'Owner.pets', 3, 15, owners);
  const paged = lazy('GET /owners?lastName,page', 'OwnerController.find', 'Owner.pets', 3, 15, owners);
  const vetsJson = lazy('GET /vets', 'VetController.showResourcesVetList', 'Vet.specialties', 1, 6, vets);
  const vetsHtml = lazy('GET /vets.html', 'VetController.findPaginated', 'Vet.specialties', 1, 5, vets);
  const visits = lazy('GET /owners/{ownerId}', 'OwnerController.findOwner', 'Owner.pets.visits', 3, 6,
    'set spring.jpa.properties.hibernate.default_batch_fetch_size (why)');
  const all = [types, search, paged, vetsJson, vetsHtml, visits];
  const after = (...fixes: Finding[]) => left(all, new Set(fixes.map(changeOf)));

  test('one entity graph fixes every page that calls its method from the same place', () => {
    expect(after()).toBe(51);
    expect(after(search)).toBe(27);
    expect(coveredBy(search, all)).toEqual([paged]);
  });
  test('the batch size works for every lazy association', () => {
    expect(after(visits)).toBe(15);
    expect(coveredBy(visits, all)).toEqual([search, paged, vetsJson, vetsHtml]);
  });
  test('two overloads can share a name, so other callers are not counted', () => {
    expect(after(vetsJson)).toBe(46);
  });
  test('the batch size leaves one query for each 16', () => {
    const many = lazy('GET /all', 'A.all', 'A.b', 2, 80, 'set spring.jpa.properties.hibernate.default_batch_fetch_size (why)');
    expect(leftOf(many, new Set([changeOf(many)]))).toBe(4);
  });
  test('two loops with the same advice are two fixes', () => {
    expect(changeOf(types)).not.toBe(changeOf({ ...types, calledFrom: 'VisitService.all:3' }));
  });
  test('the best fix leaves the fewest queries, given those already tried', () => {
    expect(bestOf(all, new Set())).toBe(visits);
    expect(bestOf(all, new Set([changeOf(visits)]))).toBe(types);
    expect(bestOf(all, new Set(all.map(changeOf)))).toBeUndefined();
  });
});

describe('fitting', () => {
  test('keeps the towers with the most queries, in their order', () => {
    expect(fitting([loop, pets, { ...loop, extraQueries: 99 }], 2).map(f => f.extraQueries)).toEqual([40, 99]);
    expect(fitting([loop, pets], 5)).toEqual([loop, pets]);
  });
});

describe('blocksOf', () => {
  test('one block per query while they fit, then an equal number of queries per block', () => {
    expect(blocksOf(21, 60)).toEqual({ blocks: 21, each: 1 });
    expect(blocksOf(500, 60)).toEqual({ blocks: 50, each: 10 });
  });
});
