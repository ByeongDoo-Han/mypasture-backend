import assert from 'node:assert/strict';
import { afterEach, test } from 'node:test';
import worker, { ORIGIN_HEADER } from './index.js';

const realFetch = globalThis.fetch;
afterEach(() => {
  globalThis.fetch = realFetch;
});

const env = (overrides = {}) => ({
  ORIGIN_URL: 'https://mypasture-staging-api-abc-du.a.run.app',
  ORIGIN_SECRET: 'edge-secret',
  ...overrides,
});

function captureFetch() {
  const calls = [];
  globalThis.fetch = async (url, init) => {
    calls.push({ url: String(url), init });
    return new Response('ok', { status: 200 });
  };
  return calls;
}

test('forwards to the origin with the secret and trusted forwarding headers', async () => {
  const calls = captureFetch();
  const request = new Request('https://api.mypasture.app/api/v1/bible?x=1', {
    headers: {
      'cf-connecting-ip': '203.0.113.7',
      'x-forwarded-for': '6.6.6.6',
      [ORIGIN_HEADER]: 'forged',
      authorization: 'Bearer t',
    },
  });
  const response = await worker.fetch(request, env());
  assert.equal(response.status, 200);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, 'https://mypasture-staging-api-abc-du.a.run.app/api/v1/bible?x=1');
  const headers = calls[0].init.headers;
  assert.equal(headers.get(ORIGIN_HEADER), 'edge-secret');
  assert.equal(headers.get('x-forwarded-for'), '203.0.113.7');
  assert.equal(headers.get('x-forwarded-host'), 'api.mypasture.app');
  assert.equal(headers.get('x-forwarded-proto'), 'https');
  assert.equal(headers.get('authorization'), 'Bearer t');
  assert.equal(calls[0].init.redirect, 'manual');
});

test('passes the request body for writes', async () => {
  const calls = captureFetch();
  const request = new Request('https://api.mypasture.app/api/v1/auth/login', { method: 'POST', body: '{"a":1}' });
  await worker.fetch(request, env());
  assert.equal(await new Response(calls[0].init.body).text(), '{"a":1}');
});

test('rejects requests over the per-IP limit without calling the origin', async () => {
  const calls = captureFetch();
  const limiter = { limit: async ({ key }) => ({ success: key !== '198.51.100.1' }) };
  const request = new Request('https://api.mypasture.app/x', { headers: { 'cf-connecting-ip': '198.51.100.1' } });
  const response = await worker.fetch(request, env({ API_RATE_LIMITER: limiter }));
  assert.equal(response.status, 429);
  assert.equal(response.headers.get('retry-after'), '60');
  assert.equal(calls.length, 0);
});

test('redirects plain HTTP to HTTPS', async () => {
  const response = await worker.fetch(new Request('http://api.mypasture.app/a?b=1'), env());
  assert.equal(response.status, 301);
  assert.equal(response.headers.get('location'), 'https://api.mypasture.app/a?b=1');
});

test('fails closed when the origin secret is missing', async () => {
  const calls = captureFetch();
  const response = await worker.fetch(new Request('https://api.mypasture.app/x'), env({ ORIGIN_SECRET: '' }));
  assert.equal(response.status, 503);
  assert.equal(calls.length, 0);
});
