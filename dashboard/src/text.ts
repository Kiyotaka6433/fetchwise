import type { Finding } from './report';

export const number = (n: number) => n.toLocaleString('en');
export const count = (n: number, one: string, many = `${one}s`) => `${number(n)} ${n === 1 ? one : many}`;
export const place = (endpoint: string) => (endpoint === 'none' ? 'Outside a request' : endpoint);
export const nameOf = (f: Finding) => f.association ?? f.repositoryMethod;
export const unitOf = (f: Finding) => (f.association ? 'call' : f.endpoint === 'none' ? 'transaction' : 'request');
export const timeOf = (at: number) => new Date(at).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
