// Edge proxy for api.mypasture.app. Replaces the GCP external HTTPS load balancer and Cloud Armor:
// - forwards to the Cloud Run run.app origin with a shared secret header the API requires
// - overwrites forwarding headers so the API sees the real client IP and public host
// - applies the same coarse per-IP limit Cloud Armor had (600 requests per minute)

export const ORIGIN_HEADER = 'X-Mypasture-Edge';

const STRIPPED_REQUEST_HEADERS = [
  'host',
  ORIGIN_HEADER,
  'forwarded',
  'x-forwarded-for',
  'x-forwarded-host',
  'x-forwarded-proto',
  'x-real-ip',
];

function jsonError(status, code, message, extraHeaders = {}) {
  return new Response(JSON.stringify({ code, message }), {
    status,
    headers: { 'content-type': 'application/json; charset=utf-8', ...extraHeaders },
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.protocol === 'http:') {
      url.protocol = 'https:';
      return Response.redirect(url.toString(), 301);
    }
    if (!env.ORIGIN_URL || !env.ORIGIN_SECRET) {
      return jsonError(503, 'EDGE_NOT_CONFIGURED', '잠시 후 다시 시도해주세요.');
    }

    const clientIp = request.headers.get('cf-connecting-ip') ?? '';
    if (env.API_RATE_LIMITER) {
      const { success } = await env.API_RATE_LIMITER.limit({ key: clientIp || 'unknown' });
      if (!success) {
        return jsonError(429, 'RATE_LIMIT_EXCEEDED', '요청이 너무 많습니다. 잠시 후 다시 시도해주세요.', {
          'retry-after': '60',
        });
      }
    }

    const target = new URL(url.pathname + url.search, env.ORIGIN_URL);
    const headers = new Headers(request.headers);
    for (const name of STRIPPED_REQUEST_HEADERS) headers.delete(name);
    headers.set(ORIGIN_HEADER, env.ORIGIN_SECRET);
    if (clientIp) headers.set('x-forwarded-for', clientIp);
    headers.set('x-forwarded-host', url.host);
    headers.set('x-forwarded-proto', 'https');

    return fetch(target, {
      method: request.method,
      headers,
      body: request.method === 'GET' || request.method === 'HEAD' ? undefined : request.body,
      redirect: 'manual',
    });
  },
};
