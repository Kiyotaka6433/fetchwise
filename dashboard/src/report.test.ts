import { describe, expect, test } from 'vitest';
import { byEndpoint, comparable, fixOf, gone, idOf, proofFor, remember, verdictOf, type Finding, type Proof, type Report } from './report';

const pets: Finding = {
  kind: 'EAGER_ASSOCIATION', repositoryMethod: 'OwnerRepository.findAll', calledFrom: 'OwnerController.list',
  endpoint: 'GET /owners', association: 'Owner.pets', calls: 2, affectedCalls: 2, extraQueries: 20,
  avoidableQueries: 18, suggestion: '@EntityGraph(attributePaths = "pets") on OwnerRepository.findAll',
};
const loop: Finding = {
  ...pets, kind: 'QUERY_PER_VALUE', repositoryMethod: 'PetRepository.findById', calledFrom: 'VisitService.all:31',
  endpoint: 'GET /visits', association: null, avoidableQueries: 30,
};
const report = (startedAt: number, findings: Finding[], seen: Report['seen'] = []): Report =>
  ({ application: 'shop', mode: 'OBSERVE', startedAt, findings, seen });

describe('byEndpoint', () => {
  test('puts the endpoint with the most avoidable queries first', () => {
    const groups = byEndpoint([loop, pets, { ...pets, association: 'Pet.type', avoidableQueries: 20 }]);
    expect(groups.map(g => [g.endpoint, g.avoidable])).toEqual([['GET /owners', 38], ['GET /visits', 30]]);
  });
});

describe('proofs', () => {
  const batch = { changes: ['spring.jpa.properties.hibernate.default_batch_fetch_size=16'], queries: 3, best: true, rejected: null };
  const lost = { changes: ['@EntityGraph(attributePaths = "pets") on OwnerRepository.findAll'], queries: 2, best: false, rejected: 'changes the response' };
  const proof: Proof = {
    endpoint: 'GET /owners', queries: 7, attempts: [batch, lost], notTried: [], careful: [], responseVaries: false, problem: null,
  };
  test('belong to the findings of their endpoint', () => {
    expect(proofFor({ ...report(1, [pets]), proofs: [proof] }, pets)).toBe(proof);
    expect(proofFor({ ...report(1, [loop]), proofs: [proof] }, loop)).toBeUndefined();
  });
  test('are missing in a report of an older version', () => {
    expect(proofFor(report(1, [pets]), pets)).toBeUndefined();
  });
  test('say what was seen, and nothing more', () => {
    expect(verdictOf(batch, proof)).toBe('Same response');
    expect(verdictOf(lost, proof)).toBe('Changes the response');
    expect(verdictOf(batch, { ...proof, responseVaries: true })).toBe('Response not compared');
  });
  test('name a setting as something to copy', () => {
    expect(fixOf(batch.changes[0]!)).toEqual({ code: batch.changes[0], text: 'Add this setting' });
  });
});

describe('gone', () => {
  test('says a finding was not seen again when its endpoint ran', () => {
    const now = report(2, [], [{ endpoint: 'GET /owners', calledFrom: 'OwnerController.list', times: 4 }]);
    expect(gone(report(1, [pets]), now)).toEqual([{ finding: pets, times: 4 }]);
  });
  test('does not claim anything about an endpoint that did not run yet', () => {
    expect(gone(report(1, [pets]), report(2, []))).toEqual([{ finding: pets, times: 0 }]);
  });
  test('ignores a finding that is still there, even when its line moved', () => {
    expect(gone(report(1, [loop]), report(2, [{ ...loop, calledFrom: 'VisitService.all:35' }]))).toEqual([]);
  });
  test('outside a request, goes by the method that ran', () => {
    const job = { ...loop, endpoint: 'none' };
    const other = { endpoint: 'none', calledFrom: 'Other.job', times: 9 };
    const same = { endpoint: 'none', calledFrom: 'VisitService.all', times: 2 };
    expect(gone(report(1, [job]), report(2, [], [other]))[0]?.times).toBe(0);
    expect(gone(report(1, [job]), report(2, [], [other, same]))[0]?.times).toBe(2);
  });
});

describe('remember', () => {
  test('keeps the last report of a run as the run before once the application restarts', () => {
    const first = report(1, [pets]);
    const second = report(2, []);
    const memory = remember(remember({}, first), second);
    expect(memory).toMatchObject({ previous: first, current: second });
    expect(remember(memory, report(2, [loop])).previous).toEqual(first);
  });
  test('keeps a finding over several restarts until its endpoint has run', () => {
    const seen = [{ endpoint: 'GET /owners', calledFrom: 'OwnerController.list', times: 4 }];
    const second = remember(remember({}, report(1, [pets, loop])), report(2, [], seen));
    const third = remember(second, report(3, []));
    expect(third.previous?.findings).toEqual([loop]);
    expect(remember(third, report(4, [])).previous?.findings).toEqual([loop]);
  });
  test('does not compare two applications that use the same address', () => {
    const other = { ...report(2, []), application: 'bank' };
    const memory = remember({ previous: report(0, [loop]), current: report(1, [pets]) }, other);
    expect(memory.previous).toBeUndefined();
    expect(memory.history).toEqual([{ startedAt: 2, found: 0, unchecked: 0 }]);
  });
});

describe('comparable', () => {
  test('only while everything that runs is counted', () => {
    expect(comparable(report(1, []))).toBe(true);
    expect(comparable({ ...report(1, []), mode: 'COUNTING_ENDPOINT' })).toBe(false);
  });
});

describe('idOf', () => {
  test('tells two loops in one method apart', () => {
    expect(idOf(loop)).not.toBe(idOf({ ...loop, calledFrom: 'VisitService.all:44' }));
  });
});

describe('fixOf', () => {
  test('separates what to type from where', () => {
    expect(fixOf(pets.suggestion)).toEqual({
      code: '@EntityGraph(attributePaths = "pets")', text: 'Add this to OwnerRepository.findAll' });
    expect(fixOf(pets.suggestion + "; or make it LAZY if most callers don't read it").text)
      .toBe("Add this to OwnerRepository.findAll; or make it LAZY if most callers don't read it");
  });
  test('turns the batch size advice into a setting', () => {
    expect(fixOf('set spring.jpa.properties.hibernate.default_batch_fetch_size (why)')).toEqual({
      code: 'spring.jpa.properties.hibernate.default_batch_fetch_size=16', text: 'Add this setting (why)' });
  });
  test('leaves other advice as it is', () => {
    expect(fixOf('collect the ids and call findAllById(ids) once')).toEqual({
      code: null, text: 'Collect the ids and call findAllById(ids) once' });
  });
});
