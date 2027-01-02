"""Prove that the comparison can fail. The Java side is changed on purpose, and every change must be reported."""


def journey(w):
    page = w.enter('client')
    java = w.n == 1

    w.go('client', '/portal/profile')
    if java:
        page.evaluate("[...document.querySelectorAll('*')].find(n => !n.children.length && n.innerText?.includes('Aarav')).textContent = 'Another Person'")
    w.step('changed answer', 'client')
    w.go('client', '/portal/dashboard')
    w.step('unchanged page', 'client')
    if java:
        page.evaluate("document.querySelector('main').style.filter = 'invert(1)'")
    w.step('changed colors', 'client')
    if java:
        page.evaluate("fetch('/api/client/projects/does-not-exist', {credentials: 'include'}).then(r => r.text())")
        page.evaluate("console.error('synthetic failure')")
        page.evaluate("document.querySelector('main').style.filter = ''")
    w.step('extra request and console error', 'client')
    if java:
        w.pair.stack.target('users').update_one({'id': w.ident('user', 'client', 1)}, {'$set': {'name': 'Changed In Storage'}})
    w.step('changed record', 'client')
    if java:
        w.pair.mail.letters.append(dict(sender='java@example.org', to=['client1@example.com'], subject='Planted', text='Synthetic', files=[]))
    w.step('extra letter', 'client')


EXPECTED = {'changed answer': {'text'}, 'unchanged page': set(), 'changed colors': {'picture'}, 'extra request and console error': {'reads', 'console'},
            'changed record': {'storage'}, 'extra letter': {'letters'}}


def verdict(steps):
    """The journey passes when each step reports the planted kinds of difference, and the untouched step reports none."""
    seen = {s['step']: {kind for kind, _ in s['differences']} for s in steps}
    return [f'{step}: expected {sorted(kinds)}, reported {sorted(seen.get(step, ()))}' for step, kinds in EXPECTED.items()
            if step not in seen or not kinds <= seen[step] or not kinds and seen[step]]
