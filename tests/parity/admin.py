# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

import hmac
import html
import json
import re
import secrets
from email.utils import parsedate_to_datetime
from client import contains, equal, snapshot
from reports import CRASH, PANIC, WATCH

SESSION = 'PHPSESSID'
REMEMBER = 'icebase_admin_remember'
BUILD = 'icebase_admin_build'


def cookie(c, name):
    value = c.sent[name]
    equal((value['path'], bool(value['httponly']), value['samesite']), ('/', True, 'Strict'))


def assets(c):
    for asset, size, checksum in [('admin.css?v=9', 11849, 4213940529), ('admin.js?v=3', 4449, 3121237486)]:
        text = c.request('/'+asset, method='GET', media=None).decode()
        snapshot(asset, text, size, checksum)


def signin(c):
    page = c.page()
    equal(c.headers['Cache-Control'], 'no-store')
    snapshot('login', page.replace(c.csrf, 'CSRF'), 1166, 2693726198)
    cookie(c, SESSION)
    original = c.cookies[SESSION]
    token = c.csrf
    form = dict(action='login', username='admin', password=c.password, csrf_token=token)
    for change in (dict(username='invalid'), dict(password=''), dict(csrf_token='')):
        error = c.page(form=form | change, status=401)
        equal(c.csrf, token)
        contains(error, 'Wrong username or password.')
        snapshot('denied', error.replace(token, 'CSRF'), 1221, 1502183767)
    c.page(form=form, status=303, location='admin.php')
    equal(REMEMBER in c.sent, False)
    equal(c.cookies[SESSION] != original, True, 'session rotation')
    page = c.page()
    equal(c.csrf, token)
    contains(page, 'Diagnostics desk', 'No issues in this view.')
    snapshot('empty', page.replace(token, 'CSRF'), 3834, 775982337)
    c.page(form=dict(action='login'), status=303, location='admin.php')
    contains(c.page(form=dict(action='logout', csrf_token='')), 'could not be applied')
    signed = c.cookies[SESSION]
    c.page(form=dict(action='logout', csrf_token=token), status=303, location='admin.php')
    equal(c.sent[REMEMBER]['max-age'], '0')
    equal(c.cookies[SESSION] != signed, True, 'logout rotation')
    contains(c.page(), 'Sign in')
    equal(c.csrf != token, True)


def remember(c):
    def signed(expiry, key=c.password_hash):
        message = f'icebase-admin-remember|{expiry}'.encode()
        return f'{expiry}.'+hmac.digest(key, message, 'sha256').hex()
    c.login('1')
    cookie(c, REMEMBER)
    value = c.cookies[REMEMBER]
    expiry = c.now+30*86400
    equal(value == signed(expiry), True, 'remember format')
    equal(parsedate_to_datetime(c.sent[REMEMBER]['expires']).timestamp(), expiry)
    c.cookies = {REMEMBER: value}
    contains(c.page(), 'Diagnostics desk')
    cookie(c, SESSION)
    for invalid in ('bad', signed(c.now), signed(expiry+1), signed(expiry, secrets.token_bytes(32)),
                    str(expiry-1)+value[value.index('.'):]):
        c.cookies = {REMEMBER: invalid}
        contains(c.page(), 'Sign in')
        equal(c.sent[REMEMBER]['max-age'], '0')
    c.at(30*86400)
    c.cookies = {REMEMBER: value}
    contains(c.page(), 'Sign in')


def filters(c):
    c.login()
    fp = c.report(dict(CRASH, os_name='Windows', app_build='9'))
    c.report(dict(CRASH, os_name='Linux'))
    c.report(dict(WATCH, os_name='Darwin', app_build='100'))
    c.report(dict(PANIC, app_build='20'))
    page = c.page()
    equal('FrostWire Android' in page, False)
    contains(page, 'Windows (1)', 'macOS (1)', 'Linux (1)', 'crash / desktop / 9,11')
    equal(re.findall(r'<option value="(\d+)"', page), ['100', '11', '9'])
    c.report(dict(WATCH, platform='android'))
    contains(c.page(), 'FrostWire Android')
    for query in ('?status[]=all', '?product=bad', '?product[]=cli', '?os=other', '?status=bad',
                  '?metrics=bad', '?os=bad', '?issue=abc', '?issue='+'0'*64):
        equal(c.page(query), c.page(), query)
    contains(c.page('?build=11&os=windows'), 'No issues', 'Windows (0)', 'Linux (1)')
    contains(c.page('?build=11&os=linux'), fp, '9,11')
    contains(c.page('?os=macos'), 'Watchdog report')
    for build in ('9', '11', '100'):
        for family, label in [('windows', 'Windows'), ('linux', 'Linux'), ('macos', 'macOS')]:
            filtered = c.page('?build=' + build + '&os=' + family)
            rows = filtered.count('class="issue-row ')
            contains(filtered, f'{label} ({rows})')
    contains(c.page('?product=cli'), 'slice (toy.rs:7)', 'Linux (1)')
    select = dict(action='select_build', status='all', os='windows', csrf_token=c.csrf, build='9')
    for change in (dict(csrf_token=''), dict(build='20'), dict(build='x/y')):
        contains(c.page(form=select | change), 'The build filter could not be saved.')
    c.page(form=select, status=303, location='admin.php?status=all&build=9&os=windows')
    cookie(c, BUILD)
    equal(c.cookies[BUILD], '9')
    equal(parsedate_to_datetime(c.sent[BUILD]['expires']).timestamp(), c.now + 365 * 86400)
    contains(c.page(), 'value="9" selected')
    contains(c.page('?build=11'), 'value="11" selected')
    for query in ('?build=', '?build[]=9', '?build=99'):
        contains(c.page(query), 'Watchdog report', fp)
    c.page(form=dict(select, product='cli', build='20', os='bad', status='bad'),
           status=303, location='admin.php?product=cli&status=open&build=20')
    equal(c.cookies[BUILD+'_cli'], '20')
    contains(c.page('?product=cli'), 'value="20" selected')
    contains(c.page(), 'value="9" selected')
    c.page(form=dict(select, build=''), status=303, location='admin.php?status=all&build=&os=windows')
    equal(c.sent[BUILD]['max-age'], '0')
    for value in ('999', 'x/y'):
        c.cookies[BUILD] = value
        contains(c.page(), 'Watchdog report', fp)


def actions(c):
    fp = c.report(CRASH)
    c.login()
    query = '?issue='+fp
    contains(c.page(), 'status-dot open unread')
    contains(c.page(query), 'status-dot open read')
    equal(c.sql('SELECT viewed_count FROM issues'), [(1,)])
    c.at(1)
    c.report(dict(CRASH, app_build='12'))
    contains(c.page(), 'status-dot open unread')
    contains(c.page(query+'&report=999'), 'Report 2 of 2', '1.2 (11)')
    contains(c.page(query+'&report=-1'), 'Report 1 of 2', '1.2 (12)')
    equal(c.sql('SELECT viewed_count FROM issues'), [(2,)])
    form = dict(csrf_token=c.csrf, fingerprint=fp, status='closed')
    for change in (dict(csrf_token='bad'), dict(status='bad'), dict(action='bad'), dict(fingerprint=fp[:12])):
        contains(c.page(form=form | change), 'could not be applied')
    contains(c.page(form=dict(form, fingerprint='0'*64)), 'issue was not found')
    delete = dict(form, action='delete')
    contains(c.page(form=delete), 'Only closed issues can be deleted.')
    for status in ('ignored', 'open', 'closed'):
        c.page('?status=all&build=11&os=linux', dict(form, status=status), 302,
               'admin.php?status=all&build=11&os=linux')
        contains(c.page('?status='+status), fp)
        contains(c.page('?status=all'), fp)
    contains(c.page(), 'No issues')
    contains(c.page(query), 'Delete closed issue')
    contains(c.page(form=dict(delete, csrf_token='')), 'could not be applied')
    c.page(form=delete, status=302, location='admin.php?')
    equal(c.sql('SELECT * FROM reports'), [])
    equal(c.sql('SELECT * FROM issues'), [])


def escaping(c):
    hostile = """<script>'"&</script>"""
    report = dict(CRASH, app_version=hostile, app_build=hostile, exception_class=hostile,
                  text_warmup_failure=hostile, os_name=hostile, cause_class=hostile, cause_frames=[])
    fp = c.report(report)
    c.login()
    page = c.page('?issue='+fp)
    equal(hostile in page, False)
    contains(page, '&lt;script&gt;&#039;&quot;&amp;&lt;/script&gt;')
    snapshot('detail', page.replace(c.csrf, 'CSRF'), 7819, 1931132973)
    copy = re.search(r'<textarea .*?>(.*?)</textarea>', page, re.S)[1]
    equal(html.unescape(copy), c.tool('get_issue', fingerprint=fp))
    raw = re.search(r'<pre id="json-.*?>(.*?)</pre>', page, re.S)[1]
    report.pop('report_nonce')
    equal(html.unescape(raw), json.dumps(report, indent=4))
    c.report(dict(WATCH, app_build='x/y'))
    c.cookies[BUILD] = 'x/y'
    contains(c.page(), fp, 'Watchdog report')


CASES = [assets, signin, remember, filters, actions, escaping]
