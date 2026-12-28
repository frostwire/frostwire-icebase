# Created by Angel Leon (@gubatron)
# Copyright (c) 2026 FrostWire LLC. SPDX-License-Identifier: MIT

import secrets
from client import contains, equal
from mcp import PATH, PING, rpc_error
from presence import beat
from reports import CRASH


def disabled(c):
    c.post(PING, 503, PATH, 'mcp_disabled', headers={'Origin': 'null'})
    c.post(dict(session_id=secrets.token_hex(16)), 503, '/presence.php', 'temporarily_unavailable')
    c.page()
    contains(c.page(form=dict(action='login', username='admin', password=c.password, csrf_token=c.csrf),
                    status=401), 'Wrong username or password.')


def misconfigured(c):
    disabled(c)


def unavailable(c):
    c.login()
    c.data.rename(c.data.parent/'offline')
    try:
        c.post(CRASH, 503, error='temporarily_unavailable')
        equal(c.page(status=503), 'Storage unavailable')
        for tool in ('list_issues', 'release_metrics'):
            rpc_error(c, dict(PING, method='tools/call', params=dict(name=tool)), -32603)
        beat(c)
    finally:
        (c.data.parent/'offline').rename(c.data)
    contains(c.page(), '<strong>1</strong> active / 5 min', 'No sessions')


def short_key(c):
    c.post(dict(session_id=secrets.token_hex(16)), 503, '/presence.php', 'temporarily_unavailable')


CASES = [disabled, misconfigured, short_key, unavailable]
