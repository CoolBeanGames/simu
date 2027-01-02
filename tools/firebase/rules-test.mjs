// Loads simu.rules into the emulator as project demo-own and checks what they allow and refuse. Run by test.py.
import { readFileSync } from 'node:fs';
const P = 'demo-own', HOST = 'http://127.0.0.1:8080';
let root = `projects/${P}/databases/(default)/documents`;
const loaded = await fetch(`${HOST}/emulator/v1/projects/${P}:securityRules`, { method: 'PUT', headers: { 'content-type': 'application/json' },
  body: JSON.stringify({ rules: { files: [{ name: 'simu.rules', content: readFileSync(new URL('./simu.rules', import.meta.url), 'utf8') }] } }) });
if (!loaded.ok) { console.log('rules not accepted:', await loaded.text()); process.exit(1); }
let failed = 0;
const str = (v) => ({ stringValue: v });
const signIn = async () => { const r = await (await fetch('http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signUp?key=fake', { method: 'POST', headers: { 'content-type': 'application/json' }, body: '{"returnSecureToken":true}' })).json(); return { uid: r.localId, token: r.idToken }; };
const hdr = (w) => ({ 'content-type': 'application/json', ...(w ? { authorization: `Bearer ${w.token}` } : {}) });
const commit = async (who, path, fields, extra = {}) => (await fetch(`${HOST}/v1/${root}:commit`, { method: 'POST', headers: hdr(who), body: JSON.stringify({ writes: [{ update: { name: `${root}/${path}`, fields }, ...extra }] }) })).status;
const claim = (who, h, key, uid = who?.uid) => commit(who, `keys/${h}`, { key: str(key) }, { updateMask: { fieldPaths: ['key'] }, updateTransforms: [{ fieldPath: 'uids', appendMissingElements: { values: [str(uid ?? 'x')] } }] });
const put = (who, path, fields) => commit(who, path, fields, { updateTransforms: [{ fieldPath: 'ts', setToServerValue: 'REQUEST_TIME' }] });
const get = async (who, path) => (await fetch(`${HOST}/v1/${root}/${path}`, { headers: hdr(who) })).status;
const expect = (label, got, ok) => { const pass = ok ? got === 200 : got === 403; if (!pass) failed++; console.log(`${pass ? 'PASS' : 'FAIL'}  ${label} (${got})`); };

const K = 'a'.repeat(32), h = 'cal' + Date.now(), a = await signIn(), a2 = await signIn(), b = await signIn();
expect('a name is claimed', await claim(a, h, K), true);
expect('another device joins with the key', await claim(a2, h, K), true);
expect('a wrong key is refused', await claim(b, h, 'b'.repeat(32)), false);
expect('signing up someone else is refused', await claim(a, h + 'x', K, b.uid), false);
expect('a short key is refused', await claim(b, h + 'y', 'short'), false);
expect('a bad name is refused', await claim(b, 'Cal!', K), false);
expect('signed out: no names', await claim(null, h + 'z', K), false);
expect('sign-ins can not be removed', await commit(a, `keys/${h}`, { key: str(K), uids: { arrayValue: { values: [str(a.uid)] } } }), false);
expect('keys are never readable', await get(a, `keys/${h}`), false);
const file = `private/${h}/files/stats`;
expect('ticks are saved', await put(a, file, { gz: str('x') }), true);
expect('the other device saves', await put(a2, file, { gz: str('y') }), true);
expect('the other device reads', await get(a2, file), true);
expect('a stranger can not read', await get(b, file), false);
expect('nor signed out', await get(null, file), false);
expect('a stranger can not write', await put(b, file, { gz: str('z') }), false);
expect('no extra fields', await put(a, file, { gz: str('x'), more: str('x') }), false);
expect('text only', await put(a, file, { gz: { integerValue: '1' } }), false);
expect('the time is the server\'s', await commit(a, file, { gz: str('x'), ts: { timestampValue: '2020-01-01T00:00:00Z' } }), false);
expect('nothing else can be written', await put(a, `other/${h}`, { gz: str('x') }), false);
const post = { user: str(h), text: str('Played Chrono Trigger (Super Nintendo) for 42 min'), at: { integerValue: '1' }, kind: str('play'), title: str('Chrono Trigger'), detail: str('Super Nintendo') };
expect('a post is made', await put(a, `posts/${h}-play-1`, post), true);
expect('it grows', await put(a2, `posts/${h}-play-1`, { ...post, text: str('longer') }), true);
expect('everyone reads it', await get(null, `posts/${h}-play-1`), true);
expect('a stranger can not post as someone', await put(b, `posts/${h}-play-2`, post), false);
expect('nor signed out', await put(null, `posts/${h}-play-2`, post), false);
expect('nor under an id of someone else', await put(a, `posts/other-play-2`, post), false);
expect('no extra fields', await put(a, `posts/${h}-play-2`, { ...post, more: str('x') }), false);
expect('no empty post', await put(a, `posts/${h}-play-2`, { ...post, text: str('') }), false);
expect('no endless post', await put(a, `posts/${h}-play-2`, { ...post, text: str('x'.repeat(1001)) }), false);
expect('only known kinds', await put(a, `posts/${h}-play-2`, { ...post, kind: str('ad') }), false);
const drop = async (who, path) => (await fetch(`${HOST}/v1/${root}:commit`, { method: 'POST', headers: hdr(who), body: JSON.stringify({ writes: [{ delete: `${root}/${path}` }] }) })).status;
expect('a stranger can not delete it', await drop(b, `posts/${h}-play-1`), false);
expect('the owner deletes it', await drop(a2, `posts/${h}-play-1`), true);
expect('deleting it again does no harm', await drop(a, `posts/${h}-play-1`), true);
const user = { user: str(h), name: str('Cal'), level: { integerValue: '3' }, deletedPosts: { arrayValue: { values: [str('play-1')] } } };
expect('who has posts', await put(a, `users/${h}`, user), true);
expect('not as someone else', await put(b, `users/${h}`, user), false);
expect('no extra fields there', await put(a, `users/${h}`, { ...user, email: str('x') }), false);

// Sink Accounts: the emulator starts with accounts.rules for every project that got none of its own.
root = 'projects/demo-accounts/databases/(default)/documents';
const google = async (who) => { const r = await (await fetch('http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signInWithIdp?key=fake', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ postBody: `id_token=${encodeURIComponent(JSON.stringify({ sub: who, email: `${who}@example.com`, email_verified: true }))}&providerId=google.com`, requestUri: 'http://localhost', returnSecureToken: true }) })).json(); return { uid: r.localId, token: r.idToken }; };
const at0 = (path) => `${root}/${path}`, now = { fieldPath: 'ts', setToServerValue: 'REQUEST_TIME' };
// Room for the tests; the app's tests, which run at the same time, may have made it already.
await fetch(`${HOST}/v1/${root}:commit`, { method: 'POST', headers: hdr({ token: 'owner' }), body: JSON.stringify({ writes: [{ update: { name: at0('signup/state'), fields: { max: { integerValue: '100000' }, n: { integerValue: '0' } } }, currentDocument: { exists: false } }] }) });
const signUp = async (who, name, drop = '') => { for (let n = 0; ; n++) {
  const writes = [
    { update: { name: at0(`keys/${name}`), fields: { key: str(K), uids: { arrayValue: { values: [str(who.uid)] } } } }, currentDocument: { exists: false } },
    { update: { name: at0(`accounts/${who.uid}`), fields: { user: str(name), token: str(K), email: str('') } } },
    { update: { name: at0(`seats/${who.uid}`), fields: { user: str(name) } }, updateTransforms: [now] },
    { update: { name: at0('signup/state'), fields: { last: str(name) } }, updateMask: { fieldPaths: ['last'] }, updateTransforms: [{ fieldPath: 'n', increment: { integerValue: '1' } }, now] },
  ].filter((w) => !drop || !w.update.name.includes(`/${drop}/`));
  const s = (await fetch(`${HOST}/v1/${root}:commit`, { method: 'POST', headers: hdr(who), body: JSON.stringify({ writes }) })).status;
  if (s !== 409 || n > 8) return s; await new Promise((r) => setTimeout(r, 300)); } };
const c = await google(h), d = await signIn(), at = { integerValue: String(Date.now()) }, on = { booleanValue: true };
const game = { user: str(h), app: str('simu'), title: str('Chrono Trigger'), detail: str('Super Nintendo'), at, on };
expect('accounts: no name without a place', await claim(c, h, K), false);
expect('nor with only the count', await signUp(c, h, 'seats'), false);
expect('nor without the count', await signUp(c, h, 'signup'), false);
expect('nor without Google', await signUp(d, h), false);
expect('a name and a place together', await signUp(c, h), true);
expect('one place for each person', await signUp(c, h + 'b'), false);
expect('the count is not public', await get(c, 'signup/state'), false);
expect('now playing is saved', await put(c, `playing/${h}`, game), true);
expect('everyone sees it', await get(null, `playing/${h}`), true);
expect('it is changed', await put(c, `playing/${h}`, { ...game, on: { booleanValue: false } }), true);
expect('a stranger can not write it', await put(d, `playing/${h}`, game), false);
expect('nor signed out', await put(null, `playing/${h}`, game), false);
expect('nor under another name', await put(c, `playing/${h}`, { ...game, user: str('someone') }), false);
expect('no extra fields', await put(c, `playing/${h}`, { ...game, more: str('x') }), false);
expect('a title is needed', await put(c, `playing/${h}`, { ...game, title: str('') }), false);
expect('no endless title', await put(c, `playing/${h}`, { ...game, title: str('x'.repeat(201)) }), false);
expect('on is yes or no', await put(c, `playing/${h}`, { ...game, on: str('yes') }), false);
expect('the time is the server\'s', await commit(c, `playing/${h}`, { ...game, ts: { timestampValue: '2020-01-01T00:00:00Z' } }), false);
const remove = async (who) => (await fetch(`${HOST}/v1/${root}:commit`, { method: 'POST', headers: hdr(who), body: JSON.stringify({ writes: [{ delete: `${root}/playing/${h}` }] }) })).status;
expect('a stranger can not delete it', await remove(d), false);
expect('the owner deletes it', await remove(c), true);
expect('profiles still take no other fields', await put(c, `profiles/${h}`, { user: str(h), name: str('x'), photo: str(''), banner: str(''), bio: str(''), playing: str('x') }), false);
const shared = { ...post, app: str('simu') };
expect('posts: one is made', await put(c, `posts/${h}-play-1`, shared), true);
expect('it grows', await put(c, `posts/${h}-play-1`, { ...shared, text: str('longer') }), true);
expect('everyone reads it', await get(null, `posts/${h}-play-1`), true);
expect('the app is needed', await put(c, `posts/${h}-play-2`, post), false);
expect('a stranger can not post as someone', await put(d, `posts/${h}-play-2`, shared), false);
expect('nor change a post', await put(d, `posts/${h}-play-1`, shared), false);
expect('nor signed out', await put(null, `posts/${h}-play-2`, shared), false);
expect('nor under an id of someone else', await put(c, `posts/other-play-2`, shared), false);
expect('a stranger can not delete it', await drop(d, `posts/${h}-play-1`), false);
const gone = { user: str(h), posts: { arrayValue: { values: [str('play-1')] } } };
expect('a stranger can not say it is deleted', await put(d, `deleted/${h}`, gone), false);
expect('the owner says so', await put(c, `deleted/${h}`, gone), true);
expect('and deletes it', await drop(c, `posts/${h}-play-1`), true);
expect('the list of the deleted stays', await drop(c, `deleted/${h}`), false);
expect('nobody removes an account but the founder', await put(c, `removed/${h}`, { by: str('haptic') }), false);
console.log(failed ? `${failed} FAILED` : 'All rules checks passed');
process.exit(failed ? 1 : 0);
