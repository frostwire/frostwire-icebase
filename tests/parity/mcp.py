# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

import secrets
from client import equal, wire, snapshot
from reports import CRASH, PANIC, without

PATH = '/mcp.php'
PING = dict(jsonrpc='2.0', id=1, method='ping')
MESSAGES = {-32700: 'Parse error', -32600: 'Invalid Request', -32601: 'Method not found',
            -32602: 'Invalid params', -32603: 'Internal error'}


def rpc_error(c, body, code, **options):
    status = 400 if code in (-32700, -32600) else 200
    expected = dict(jsonrpc='2.0', id=None if status == 400 else 1,
                    error=dict(code=code, message=MESSAGES[code]))
    equal(c.request(PATH, body, status, headers=c.auth, **options), wire(expected))


def access(c):
    for origin in ('null', 'https://icebase.frostwire.com'):
        c.post(PING, 403, PATH, 'forbidden_origin', headers={'Origin': origin})
        c.post(PING, 403, PATH, 'forbidden_origin', headers=dict(c.auth, Origin=origin))
    for value in ('', 'Basic '+c.token, 'bearer '+c.token, 'Bearer  '+c.token,
                  'Bearer '+secrets.token_hex(24)):
        c.post(PING, 401, PATH, 'unauthorized', headers={'Authorization': value} if value else {},
               method='GET')
        equal(c.headers['WWW-Authenticate'], 'Bearer')
    for method in ('GET', 'PUT', 'DELETE'):
        c.post(PING, 405, PATH, 'method_not_allowed', method=method, headers=c.auth)
        equal(c.headers['Allow'], 'POST')
    c.post(PING, 415, PATH, 'unsupported_media_type', headers=c.auth, media='text/plain')
    big = wire(PING).ljust(65537)
    equal(c.request(PATH, big[:-1], media='Application/JSON; charset=utf-8', headers=dict(c.auth, Origin='')),
          wire(dict(jsonrpc='2.0', id=1, result={})))
    rpc_error(c, big, -32700)
    c.post(big, 413, PATH, 'request_too_large', headers=c.auth, chunked=True)
    equal(c.reports.exists() or c.metrics.exists(), False)


def protocol(c):
    for bad in (b'', b'{', b'"\xff"', b'['*16 + b']'*16):
        rpc_error(c, bad, -32700)
    for bad in ([], [PING], {}, 1, b'null', without(PING, 'method'), dict(PING, method=1),
                dict(PING, jsonrpc=2), b'['*15+b']'*15):
        rpc_error(c, bad, -32600)
    for ident in (None, 1.0, 2**63, True, [], {}):
        rpc_error(c, dict(PING, id=ident), -32600)
    for ident in ('', 'a/b💡', -1, 2**63-1):
        equal(c.rpc('ping', [], ident), {})
    for method in ('notifications/initialized', 'unknown', 'tools/call'):
        equal(c.request(PATH, dict(jsonrpc='2.0', method=method, params=False),
                        202, headers=c.auth), b'')
    rpc_error(c, dict(PING, method='unknown'), -32601)
    rpc_error(c, dict(PING, params='x'), -32602)
    for params in ({}, dict(name='delete_issue'), dict(name=1), dict(name='list_issues', arguments=1)):
        rpc_error(c, dict(PING, method='tools/call', params=params), -32602)
    versions = ['2025-06-18', '2025-03-26', '2024-11-05']
    for version in versions + ['unknown', None]:
        result = c.rpc('initialize', dict(protocolVersion=version))
        equal(result['protocolVersion'], version if version in versions else versions[0])
        result['protocolVersion'] = versions[0]
        snapshot('initialize', wire(result).decode(), 579, 3709531558)
    listing = c.rpc('tools/list')
    equal([t['name'] for t in listing['tools']],
          ['list_issues', 'get_issue', 'set_issue_status', 'release_metrics'])
    # PHP has no sort argument. Compare every other property against its snapshot.
    listing['tools'][0]['inputSchema']['properties'].pop('sort', None)
    snapshot('tools', wire(listing).decode(), 3774, 1225179522)
    equal(c.reports.exists() or c.metrics.exists(), False)


def arguments(c):
    for tool in ('list_issues', 'get_issue', 'set_issue_status', 'release_metrics'):
        c.tool(tool, 'unknown argument: x, y', x=1, y=2)
    for tool, key, options in [
        ('list_issues', 'status', 'open, closed, ignored'), ('list_issues', 'os', 'windows, macos, linux'),
        ('list_issues', 'product', 'desktop, cli, android'), ('release_metrics', 'product', 'desktop, cli, android'),
        ('release_metrics', 'range', '24h, 7d, 30d'), ('set_issue_status', 'status', 'open, closed, ignored')]:
        for bad in ('other', None, 1, []):
            c.tool(tool, f'{key} must be one of: {options}', **{key: bad})
    for key, bad, message in [
        ('limit', [0, 201, 1.0, True, '1'], 'limit must be between 1 and 200'),
        ('build', ['', 1, 'a', '1'*10], 'build must be a build number, e.g. "333"'),
        ('since', [False, 'bad-time'], 'since must be an ISO-8601 time, e.g. 2026-10-20T00:00:00Z')]:
        for value in bad:
            c.tool('list_issues', message, **{key: value})
    for value in (0, 9, 1.0, True, '1'):
        c.tool('release_metrics', 'top must be between 1 and 8', top=value)
    for prefix in (None, 1, 'a'*7, 'a'*65, 'A'*8, 'g'*8):
        c.tool('get_issue', 'fingerprint must be at least 8 hex characters', fingerprint=prefix)
    c.tool('get_issue', '00000000 matches 0 issues; give a longer prefix', fingerprint='00000000')
    for value in (None, [], ['a'*8]*51, {'a': 'b'}, 'a'*8):
        c.tool('set_issue_status', 'give a status and 1 to 50 fingerprints', status='open', fingerprints=value)
    c.tool('set_issue_status', 'give a status and 1 to 50 fingerprints', fingerprints=['a'*8])
    fp = c.report(PANIC)
    for value in (-1, 1.0, '1', False):
        c.tool('get_issue', 'report must be 0 or greater', fingerprint=fp, report=value)
    equal(c.tool('list_issues', build='1'*9)['total'], 0)
    equal(c.tool('list_issues', limit=None, since='2031-12-31 +1 day', build=None)['total'], 1)
    equal(c.tool('list_issues', since='2999-01-01T00:00:00Z')['total'], 0)
    equal(c.tool('release_metrics', top=8)['product'], 'desktop')


def changes(c):
    fp = c.report(CRASH)
    other = c.report(PANIC)
    prefixes = [fp[:8], fp, '00000000', None, 'x']
    bad = 'not a fingerprint prefix (at least 8 hex characters), skipped'
    line = fp[:12]+': open -> closed'
    equal(c.tool('set_issue_status', status='closed', fingerprints=prefixes),
          '\n'.join([line, line, '00000000: 0 matches, skipped', '?: '+bad, 'x: '+bad]))
    equal(c.tool('list_issues')['issues'][0]['id'], other[:12])
    equal(c.tool('set_issue_status', status='ignored', fingerprints=[fp]*50),
          '\n'.join([fp[:12]+': closed -> ignored']*50))
    # Seed a prefix collision without searching for one.
    fake = fp[:8]+other[8:]
    c.sql('UPDATE issues SET fingerprint=? WHERE fingerprint=?', (fake, other))
    c.sql('UPDATE reports SET issue_fingerprint=? WHERE issue_fingerprint=?', (fake, other))
    c.tool('get_issue', fp[:8]+' matches 2 issues; give a longer prefix', fingerprint=fp[:8])
    equal(c.tool('set_issue_status', status='open', fingerprints=[fp[:8]]), fp[:8]+': 2 matches, skipped')
    equal(c.tool('set_issue_status', status='open', fingerprints=[fp]), fp[:12]+': ignored -> open')


def listing(c):
    stamps = []
    for i in range(70):
        c.at(i)
        stamps.append(c.stamp)
        base = dict(CRASH, exception_class=f'demo.Fault{i}')
        os_name = ('Windows '+str(i%2+10) if i < 60 else 'Mac OS X' if i < 65 else 'Linux')
        if i == 69:
            c.report(dict(base, os_name='Windows', app_build='333'))
        fp = c.report(dict(base, os_name=os_name, app_build='334' if i < 65 or i == 69 else '333'))

    def check(total, returned=None, **args):
        data = c.tool('list_issues', **args)
        rows = data['issues']
        equal((data['total'], data['returned'], len(rows)), (total, returned or total, returned or total))
        return rows

    check(70, 50)
    rows = check(70, limit=200)
    equal([row['last_seen'] for row in rows], stamps[::-1])
    equal(rows[0], dict(id=fp[:12], title='Fault69', raw_title='demo.Fault69', status='open',
                        occurrences=2, first_seen=c.stamp, last_seen=c.stamp,
                        builds={'333': 1, '334': 1}, platforms='desktop', os=['windows', 'linux']))
    equal([row['title'] for row in check(70, 3, limit=3)], ['Fault69', 'Fault68', 'Fault67'])
    for family, n in [('windows', 61), ('macos', 5), ('linux', 5)]:
        for row in check(n, os=family, limit=200):
            equal(family in row['os'], True)
    check(66, build='334', limit=200)
    check(60, build='334', os='windows', limit=200)
    check(1, build='333', os='windows')
    check(1, build='334', os='linux')
    check(0, build='333', os='macos')
    check(0, build='334', product='cli')
    recent = check(6, 2, os='windows', since=stamps[55], limit=2)
    equal([r['title'] for r in recent], ['Fault69', 'Fault59'])
    c.tool('set_issue_status', fingerprints=[rows[5]['id']], status='closed')
    check(4, os='macos')
    check(1, os='macos', status='closed')


def short_bearer(c):
    c.post(PING, 401, PATH, 'unauthorized', headers=c.auth)


def long_bearer(c):
    c.post(PING, 401, PATH, 'unauthorized', headers=c.auth)


CASES = [access, protocol, arguments, changes, listing, short_bearer, long_bearer]
