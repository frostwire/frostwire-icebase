"""Dashboard checks beyond the reference application's behavior."""
from argparse import Namespace
from base64 import b64encode
from hashlib import sha256
from pathlib import Path
import html
import json
import re
import secrets
import sys

sys.path.insert(0, str(Path(__file__).parent / 'parity'))
from admin import REMEMBER, SESSION
from client import contains, equal
from reports import CRASH
from run import credentials, server
from storage import large_filter

args = Namespace(target='command', command=['./icebase', '--config', 'examples/frostwire.toml'])
keys = credentials()
path = '/admin.php'

with server(args, keys, 'boundaries') as c:
    c.request(path, method='GET', headers={'X-Forwarded-Proto': 'https'})
    contains(c.headers['Set-Cookie'], 'Secure', 'HttpOnly', 'SameSite=Strict')
    equal(c.headers['X-Frame-Options'], 'DENY')
    equal(c.headers['X-Content-Type-Options'], 'nosniff')
    equal(c.headers['Referrer-Policy'], 'no-referrer')
    policy = c.headers['Content-Security-Policy']
    contains(policy, "default-src 'none'", "frame-ancestors 'none'", "form-action 'self'")
    for body, status in [(b'bad=%FF', 400), (b'a=b&a=c', 400), (b'p=' + b'a'*1025, 400),
                         (b'x'*8193, 413), (b'&'.join(f'k{i}='.encode() for i in range(65)), 400)]:
        c.request(path, body, status, media='application/x-www-form-urlencoded')
    c.page()
    original = c.cookies[SESSION]
    c.login('1')
    signed = c.cookies[SESSION]
    equal(signed != original, True)
    equal(REMEMBER in c.sent and SESSION in c.sent, True)
    c.forbidden.update([original, signed, c.csrf, c.cookies[REMEMBER]])
    fp = c.report(CRASH)
    for headers in ({'Sec-Fetch-Site': 'same-site'}, {'Sec-Fetch-Site': 'cross-site'}, {'Origin': 'null'}):
        # A link from another site loads itself again, this time with the cookies.
        link = c.request(path+'?issue='+fp+"&x='b", method='GET',
                         headers=dict(headers, Cookie=SESSION+'='+signed)).decode()
        contains(link, 'url=?issue='+fp+'&amp;x=&#039;b&amp;via=link')
        equal('Set-Cookie' in c.headers, False)
        c.request(path, b'action=logout', 403, media='application/x-www-form-urlencoded',
                  headers=dict(headers, Cookie=SESSION+'='+signed))
    foreign = '; '.join(['big='+'x'*1100, 'twice=1', 'twice=2', SESSION+'='+signed, SESSION+'=other'])
    contains(c.request(path, method='GET', headers={'Cookie': foreign}).decode(), 'Diagnostics desk')
    equal(c.sql('SELECT viewed_count FROM issues'), [(0,)])
    c.page('?issue='+fp, form=dict(action='delete', fingerprint=fp, csrf_token=''))
    equal(c.sql('SELECT viewed_count FROM issues'), [(0,)])
    c.cookies = {SESSION: original}
    contains(c.page(), 'Sign in')
    c.cookies = {SESSION: signed[:64]+secrets.token_hex(32)}
    contains(c.page(), 'Sign in')
    c.cookies = {SESSION: signed}
    detail = c.page('?issue='+fp+'&report='+'9'*1024)
    contains(detail, 'Report 1 of 1')
    c.page(form=dict(fingerprint=fp, status='closed', csrf_token=c.csrf), status=302, location='admin.php?')
    detail = c.page('?issue='+fp)
    handlers = re.findall(r'on(?:change|click)="([^"]+)"', detail)
    equal(len(handlers), 2)
    for handler in handlers:
        contains(policy, 'sha256-'+b64encode(sha256(handler.encode()).digest()).decode())
    c.at(86400)
    contains(c.page(), 'Sign in')
    c.privacy()
print('PASS dashboard headers, input bounds, session rotation and expiry')

with server(args, keys, 'throttle') as c:
    for i in range(6):
        c.cookies = {}
        c.page()
        c.page(form=dict(action='login', username='admin', csrf_token=c.csrf,
                         password=c.password if i == 5 else secrets.token_hex(8)), status=401)
    c.privacy()
print('PASS account limit across new sessions')

with server(args, keys, 'pages') as c:
    large_filter(c)
    c.login()
    first = c.page('?status=closed')
    second = c.page('?status=closed&page=2')
    contains(first, 'Next page')
    contains(second, 'Previous page', 'Next page')
    ids = re.findall(r'&issue=([0-9a-f]{64})', first+second)
    equal((len(ids), len(set(ids))), (200, 200))
    # Put the most frequent issue last by timestamp and split a tie across pages.
    [(last,)] = c.sql("SELECT max(fingerprint) FROM issues")
    c.sql("UPDATE issues SET occurrence_count=20, last_seen_at='2031-01-01T00:00:00Z' WHERE fingerprint=?", (last,))
    base = '?status=closed&build=9&os=macos'
    ranked = base+'&sort=reports'
    top = c.page(ranked)
    more = c.page(ranked+'&page=2')
    expected = [last] + sorted(ids)[:199]
    equal(re.findall(r'&issue=([0-9a-f]{64})', top+more), expected)
    contains(top, ranked+'&page=2', ranked+'&issue='+last, '?status=open&build=9&os=macos&sort=reports',
             '?status=closed&build=9&os=linux&sort=reports')
    contains(more, ranked+'&page=1', ranked+'&page=2&issue='+expected[100],
             f'href="{base}">Newest</a>', f'class="active" href="{ranked}">Most reports</a>')
    contains(c.page(ranked+'&issue='+last), ranked+'&issue='+last+'&report=1')
    for value in ('newest', 'unknown', 'reports%26page%3D2'):
        equal(c.page(base+'&sort='+value), c.page(base))
    assert 'sort=newest' not in c.page(base)
    contains(c.page('?status=closed&page='+'9'*1024), 'Next page')
    c.privacy()
print('PASS issue paging across tied timestamps')

with server(args, keys, 'sorting') as c:
    c.login()
    fp = c.report(dict(CRASH, os_name='Linux'))
    query = '?status=all&build=11&os=linux&sort=reports'
    page = c.page(query)
    build = re.search(r'<form class="build-filter".*?</form>', page, re.S)[0]
    fields = dict(re.findall(r'name="(\w+)" value="([^"]*)"', build))
    equal(fields['sort'], 'reports')
    c.page(form=dict(fields, build='11'), status=303, location=query)
    c.page(form=dict(fields, build='11', sort='bad'), status=303, location=query.split('&sort')[0])
    for action in ('status', 'delete'):
        c.page(query+'&issue='+fp, form=dict(action=action, fingerprint=fp, status='closed', csrf_token=c.csrf),
               status=302, location=query)
    c.privacy()
print('PASS inbox order through build, status and delete redirects')

with server(args, keys, 'labels') as c:
    c.login()
    c.page()
    label = '''"></div><script>'&</script>'''
    c.sql("INSERT INTO release_metrics VALUES('hour',?,'desktop',?,'1',1,0,1,0)",
          (c.stamp[:13], label), metrics=True)
    page = c.page()
    equal(label in page, False)
    charts = re.findall(r'data-chart="([^"]*)"', page)
    equal(len(charts), 3)
    for data in charts:
        equal(json.loads(html.unescape(data))['series'][0]['label'], label+' (1)')
    c.privacy()
print('PASS imported chart labels as escaped JSON attributes')
