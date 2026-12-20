"""Calls tools through the real MCP server: t.py tool '{"json": 1}' [tool json ...]. Pictures go to shot_N.jpg."""
import base64, json, os, subprocess, sys, time
S = 'C:/Users/kompikxd/AppData/Local/Temp/claude/s/299887444814/scratchpad/'
p = subprocess.Popen(['node', 'F:/PROJEKTY MC/flashback-mcp/server/index.mjs'], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding='utf-8',
                     env={**os.environ, 'FLASHBACK_MCP_DIR': S + 'bridge'})
n = 0
def rpc(method, params):
    global n; n += 1
    p.stdin.write(json.dumps({'jsonrpc': '2.0', 'id': n, 'method': method, 'params': params}) + '\n'); p.stdin.flush()
    return json.loads(p.stdout.readline())
rpc('initialize', {'protocolVersion': '2025-06-18', 'capabilities': {}, 'clientInfo': {'name': 't', 'version': '1'}})
a = sys.argv[1:]
limit = int(os.environ.get('LIMIT', 1500))
for i in range(0, len(a), 2):
    s = time.time()
    r = rpc('tools/call', {'name': a[i], 'arguments': json.loads(a[i + 1])})
    r = r.get('result', r)
    print(f'--- {a[i]} {time.time() - s:.1f}s', 'ERROR' if r.get('isError') else '')
    for c in r.get('content', [r]):
        if c.get('type') == 'image':
            k = len([f for f in os.listdir(S) if f.startswith('shot_')])
            open(S + f'shot_{k}.jpg', 'wb').write(base64.b64decode(c['data'])); print(f'shot_{k}.jpg')
        else: print((c.get('text') or json.dumps(c))[:limit])
p.stdin.close()
