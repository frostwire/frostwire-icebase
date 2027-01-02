"""MCP boundaries and the MCP portions of the mixed outage cases."""
from argparse import Namespace
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).parent / 'parity'))
from client import equal
from mcp import PATH, PING, rpc_error
from reports import CRASH
from run import credentials, server


args = Namespace(target='command', command=['./icebase', '--config', 'examples/frostwire.toml'])
keys = credentials()
for case in ('disabled', 'misconfigured'):
    with server(args, keys, case) as c:
        c.post(PING, 503, PATH, 'mcp_disabled', headers={'Origin': 'null'})
        c.privacy()
    print('PASS MCP', case)

with server(args, keys, 'limits') as c:
    equal(c.rpc('ping', ident=-(2**63)), {})
    fp = c.report(CRASH)
    equal(c.tool('get_issue', fingerprint=fp, report=2**63-1),
          c.tool('get_issue', fingerprint=fp, report=1))
    c.tool('get_issue', 'report must be 0 or greater', fingerprint=fp, report=2**63)
    c.tool('set_issue_status', 'give a status and 1 to 50 fingerprints',
           status='closed', fingerprints=[fp]*65)
    prefix = 'a'*63
    equal(c.tool('set_issue_status', status='ignored', fingerprints=[prefix+'💡']),
          prefix+': not a fingerprint prefix (at least 8 hex characters), skipped')
    rpc_error(c, dict(PING, method='tools/call', params=dict(
        name='list_issues', arguments={str(i): i for i in range(65)})), -32602)
    equal(c.tool('list_issues', since='2032-01-01T01:00:00+01:00')['total'], 1)
    c.report(CRASH)
    c.at(1)
    tied = [c.report(dict(CRASH, exception_class='demo.'+name)) for name in ('One', 'Two')]
    c.at(2)
    latest = c.report(dict(CRASH, exception_class='demo.Three'))
    def ids(**args):
        return [row['id'] for row in c.tool('list_issues', **args)['issues']]
    equal(ids(), ids(sort='newest'))
    equal(ids()[0], latest[:12])
    equal(ids(sort='reports'), [item[:12] for item in [fp, latest, *sorted(tied)]])
    equal(ids(sort='reports', limit=1), [fp[:12]])
    for value in ('', 'bad', 'reports newest', 1, None):
        c.tool('list_issues', 'sort must be one of: newest, reports', sort=value)
    sort = c.rpc('tools/list')['tools'][0]['inputSchema']['properties']['sort']
    equal((sort['type'], sort['enum'], sort['default']), ('string', ['newest', 'reports'], 'newest'))
    c.tool('release_metrics')
    c.privacy()
    offline = c.data.parent / 'offline'
    c.data.rename(offline)
    try:
        for name in ('list_issues', 'release_metrics'):
            rpc_error(c, dict(PING, method='tools/call', params=dict(name=name)), -32603)
        equal(c.rpc('ping'), {})
    finally:
        offline.rename(c.data)
    c.privacy()
print('PASS MCP limits and unavailable storage')
