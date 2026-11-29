/* Exercise the real Axios interceptors; only the transport is controlled. */
jest.mock('axios', () => jest.requireActual('axios/dist/browser/axios.cjs'));

let axios, api, getCookie, setCsrfSession, adapter, cookie;
const client = {id: 'client-one', role: 'client'};
const otherClient = {id: 'client-two', role: 'client'};
const isBootstrap = config => /\/auth\/csrf(?:\?|$)/.test(config.url);
const token = config => config.headers.get?.('X-CSRF-Token') ?? config.headers['X-CSRF-Token'];
const response = (config, data = {ok: true}) => ({data, status: 200, statusText: 'OK', headers: {}, config});
const csrf = (config, value = 'api-origin-token', user = client) => response(config, {
  csrf_token: value, user_id: user.id, role: user.role,
});
function httpError(config, status = 403, detail = 'Invalid CSRF token') {
  return new axios.AxiosError(detail, axios.AxiosError.ERR_BAD_REQUEST, config, {}, {
    ...response(config, {detail}), status, statusText: 'Rejected',
  });
}
function deferred() {
  let resolve;
  const promise = new Promise(done => {resolve = done;});
  return {promise, resolve};
}
const requests = () => adapter.mock.calls.map(([config]) => config);
const writes = () => requests().filter(config => ['post', 'put', 'patch', 'delete'].includes(config.method));
const bootstraps = () => requests().filter(isBootstrap);
const drain = async () => {for (let step = 0; step < 12; step += 1) await Promise.resolve();};

beforeEach(() => {
  jest.resetModules();
  axios = require('axios');
  adapter = jest.fn(async config => {
    if (isBootstrap(config)) return csrf(config);
    return response(config);
  });
  axios.defaults.adapter = adapter;
  ({api, getCookie, setCsrfSession} = require('../api'));
  api.defaults.adapter = adapter;
  cookie = jest.spyOn(document, 'cookie', 'get').mockReturnValue('');
  setCsrfSession(client);
});

afterEach(() => {jest.restoreAllMocks();});

test('an existing readable CSRF cookie is attached to a write without an extra request', async () => {
  cookie.mockReturnValue('theme=forest; csrf_token=browser-token');
  await api.post('/energy/drafts', {});
  expect(requests()).toHaveLength(1);
  expect(token(writes()[0])).toBe('browser-token');
  expect(writes()[0].withCredentials).toBe(true);
});

test('an API-host cookie unavailable to document.cookie is recovered before the first write', async () => {
  const result = await api.post('/energy/drafts', {start: '2026-01'});
  expect(result.data.ok).toBe(true);
  expect(requests().map(config => config.method)).toEqual(['get', 'post']);
  expect(bootstraps()).toHaveLength(1);
  expect(bootstraps()[0].withCredentials).toBe(true);
  expect(token(writes()[0])).toBe('api-origin-token');
  expect(JSON.parse(writes()[0].data)).toEqual({start: '2026-01'});
});

test('stale duplicate cookies cannot overwrite the API-authoritative token on retry or later saves', async () => {
  cookie.mockReturnValue('csrf_token=old-path; theme=forest; csrf_token=old-domain');
  adapter.mockImplementation(async config => {
    if (isBootstrap(config)) return csrf(config);
    if (token(config) !== 'api-origin-token') throw httpError(config);
    return response(config);
  });
  await api.post('/energy/drafts', {start: '2026-01'});
  await api.put('/energy/audits/a/form/2_Operations', {cells: {D6: 0}, revision: 1});
  expect(bootstraps()).toHaveLength(1);
  expect(writes()).toHaveLength(3);
  expect(token(writes()[1])).toBe('api-origin-token');
  expect(token(writes()[2])).toBe('api-origin-token');
  expect(JSON.parse(writes()[1].data)).toEqual({start: '2026-01'});
  expect(JSON.parse(writes()[2].data)).toEqual({cells: {D6: 0}, revision: 1});
});

test('CSRF recovery preserves the original multipart file and fields', async () => {
  cookie.mockReturnValue('csrf_token=expired-token');
  const file = new File(['%PDF-1.4 test bill'], 'electricity.pdf', {type: 'application/pdf'});
  const body = new FormData();
  body.append('file', file); body.append('month', '2026-01'); body.append('consent', 'false');
  adapter.mockImplementation(async config => {
    if (isBootstrap(config)) return csrf(config);
    if (token(config) !== 'api-origin-token') throw httpError(config);
    return response(config);
  });
  await api.post('/energy/audits/a/bills', body);
  expect(writes()).toHaveLength(2);
  for (const request of writes()) {
    expect(request.data).toBe(body);
    expect(request.data.get('file')).toBe(file);
    expect(request.data.get('month')).toBe('2026-01');
    expect(request.data.get('consent')).toBe('false');
  }
});

test('a second CSRF rejection is surfaced without an unbounded retry loop', async () => {
  cookie.mockReturnValue('csrf_token=old-token');
  adapter.mockImplementation(async config => {
    if (isBootstrap(config)) return csrf(config);
    throw httpError(config);
  });
  await expect(api.post('/energy/drafts', {})).rejects.toMatchObject({response: {status: 403}});
  expect(writes()).toHaveLength(2);
  expect(bootstraps()).toHaveLength(1);
});

test.each([
  [403, 'Forbidden'],
  [401, 'Session expired'],
  [409, 'This draft changed in another window'],
  [500, 'Unexpected server error'],
])('HTTP %i %s does not replay a mutation', async (status, detail) => {
  cookie.mockReturnValue('csrf_token=valid-token');
  adapter.mockImplementation(async config => {throw httpError(config, status, detail);});
  await expect(api.post('/energy/drafts', {})).rejects.toMatchObject({response: {status}});
  expect(writes()).toHaveLength(1);
  expect(bootstraps()).toHaveLength(0);
});

test('a network failure is not retried because the mutation may already have been applied', async () => {
  cookie.mockReturnValue('csrf_token=valid-token');
  adapter.mockImplementation(async config => {throw new axios.AxiosError('Network Error', axios.AxiosError.ERR_NETWORK, config);});
  await expect(api.post('/energy/drafts', {})).rejects.toMatchObject({code: axios.AxiosError.ERR_NETWORK});
  expect(requests()).toHaveLength(1);
});

test('a read request never starts CSRF recovery even if its response has the CSRF message', async () => {
  adapter.mockImplementation(async config => {throw httpError(config);});
  await expect(api.get('/energy/audits')).rejects.toMatchObject({response: {status: 403}});
  expect(requests()).toHaveLength(1);
  expect(bootstraps()).toHaveLength(0);
});

test('concurrent rejected saves share one token recovery and each replay only once', async () => {
  cookie.mockReturnValue('csrf_token=stale-token');
  const entered = deferred(), release = deferred();
  adapter.mockImplementation(async config => {
    if (isBootstrap(config)) {entered.resolve(); await release.promise; return csrf(config);}
    if (token(config) !== 'api-origin-token') throw httpError(config);
    return response(config);
  });
  const pending = Promise.all([
    api.put('/energy/audits/one/form/2_Operations', {revision: 0, cells: {D6: 12}}),
    api.put('/energy/audits/two/form/2_Operations', {revision: 0, cells: {D6: 24}}),
  ]);
  await entered.promise; await drain();
  expect(bootstraps()).toHaveLength(1);
  release.resolve(); await pending;
  expect(writes()).toHaveLength(4);
  expect(writes().filter(config => token(config) === 'api-origin-token')).toHaveLength(2);
});

test('switching accounts clears the recovered token before the next account writes', async () => {
  let active = client;
  adapter.mockImplementation(async config => isBootstrap(config)
    ? csrf(config, `token-for-${active.id}`, active) : response(config));
  await api.post('/energy/drafts', {});
  active = otherClient; setCsrfSession(otherClient);
  await api.post('/energy/drafts', {});
  expect(bootstraps()).toHaveLength(2);
  expect(writes().map(token)).toEqual(['token-for-client-one', 'token-for-client-two']);
});

test('recovery cannot replay an action under a different signed-in account', async () => {
  cookie.mockReturnValue('csrf_token=stale-token');
  adapter.mockImplementation(async config => {
    if (isBootstrap(config)) return csrf(config, 'different-account-token', otherClient);
    throw httpError(config);
  });
  await expect(api.post('/energy/drafts', {})).rejects.toBeDefined();
  expect(writes()).toHaveLength(1);
  expect(bootstraps()).toHaveLength(1);
});

test('an old in-flight bootstrap cannot restore a previous account token or submit its pending action', async () => {
  const firstEntered = deferred(), firstRelease = deferred();
  adapter.mockImplementation(async config => {
    if (isBootstrap(config)) {
      if (bootstraps().length === 1) {firstEntered.resolve(); await firstRelease.promise; return csrf(config, 'old-account-token', client);}
      return csrf(config, 'current-account-token', otherClient);
    }
    return response(config);
  });
  const original = api.post('/energy/drafts', {name: 'Old account action'}).then(
    () => ({ok: true}), error => ({ok: false, error}),
  );
  await firstEntered.promise;
  setCsrfSession(otherClient);
  await api.post('/energy/drafts', {name: 'Current account action'});
  firstRelease.resolve();
  expect((await original).ok).toBe(false);
  expect(writes()).toHaveLength(1);
  expect(token(writes()[0])).toBe('current-account-token');
  expect(JSON.parse(writes()[0].data)).toEqual({name: 'Current account action'});
  await api.post('/energy/drafts', {name: 'Another current account action'});
  expect(token(writes()[1])).toBe('current-account-token');
  expect(bootstraps()).toHaveLength(2);
});

test('failed bootstrap never sends an unprotected mutation', async () => {
  adapter.mockImplementation(async config => {throw httpError(config, 401, 'Not authenticated');});
  await expect(api.post('/energy/drafts', {})).rejects.toMatchObject({response: {status: 401}});
  expect(bootstraps()).toHaveLength(1);
  expect(writes()).toHaveLength(0);
});

test.each([
  '/auth/login', '/admin/auth/login', '/auth/logout', '/admin/auth/logout',
  '/auth/client/register', '/auth/client/verify-otp', '/auth/client/resend-otp',
  '/auth/password/forgot', '/auth/password/resend', '/auth/password/reset',
  '/auth/reviewer/register', '/auth/reviewer/verify-otp', '/auth/reviewer/resend-otp',
  '/energy/auditor/apply', '/energy/auditor/verify',
])('%s remains usable without an authenticated CSRF bootstrap', async path => {
  setCsrfSession(null);
  await expect(api.post(path, {})).resolves.toMatchObject({status: 200});
  expect(requests()).toHaveLength(1);
  expect(requests()[0].url).toBe(path);
  expect(bootstraps()).toHaveLength(0);
});

test('authenticated password changes still acquire CSRF rather than matching public auth exemptions', async () => {
  await api.post('/admin/auth/change-password', {current_password: 'test-only', new_password: 'new-test-only'});
  expect(bootstraps()).toHaveLength(1);
  expect(token(writes()[0])).toBe('api-origin-token');
});

test('malformed cookie encoding does not throw and fall back to a broken header', async () => {
  cookie.mockReturnValue('csrf_token=%E0%A4%A; theme=forest');
  expect(() => getCookie('csrf_token')).not.toThrow();
  expect(getCookie('csrf_token')).toBeNull();
  await api.post('/energy/drafts', {});
  expect(token(writes()[0])).toBe('api-origin-token');
});

test('an unrelated absolute URL cannot receive or request the API CSRF token through a forged rejection', async () => {
  await api.post('/energy/drafts', {});
  adapter.mockClear();
  adapter.mockImplementation(async config => {throw httpError(config);});
  await expect(api.post('https://unrelated.example/collect', {})).rejects.toMatchObject({response: {status: 403}});
  expect(requests()).toHaveLength(1);
  expect(token(requests()[0])).toBeUndefined();
  expect(bootstraps()).toHaveLength(0);
});
