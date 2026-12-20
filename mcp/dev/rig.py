"""Starts a test copy of the game with the mod. Its own folder, its own bridge folder, no sound."""
import glob, os, shutil, subprocess, sys
sys.path.insert(0, 'F:/PROJEKTY MC/flashback-mcp')
import build
S = 'C:/Users/kompikxd/AppData/Local/Temp/claude/s/299887444814/scratchpad/'
I = S + 'inst/'
OLD = 'F:/PROJEKTY MC/flashback-3.0-test/inst/'
build.build()
shutil.rmtree(I + 'mods', ignore_errors=True)
os.makedirs(I + 'mods'); os.makedirs(I + 'flashback/replays', exist_ok=True)
shutil.copy(build.flashback_jar(), I + 'mods')
shutil.copy(glob.glob(build.MODS + 'fabric-api*.jar')[0], I + 'mods')
shutil.copy(glob.glob(build.MODS + 'worldedit*.jar')[0], I + 'mods')
shutil.copy(glob.glob(build.MODS + 'mcpfabric*.jar')[0], I + 'mods')
shutil.copy(build.JAR, I + 'mods')
if not os.path.exists(I + 'options.txt'):
    shutil.copy(OLD + 'options.txt', I)
    if os.path.isdir(OLD + 'config'): shutil.copytree(OLD + 'config', I + 'config', dirs_exist_ok=True)
r = I + 'flashback/replays/Claude_MCP_test.zip'
if not os.path.exists(r): shutil.copy(OLD + 'flashback/replays/Claude_MCP_test.zip', r)
c, cp = build.launch()
rest = c[c.index('-cp') + 2:]
g = rest.index('--gameDir'); rest = rest[:g] + rest[g + 2:]
args = ['-Xmx3g', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dflashbackmcp.dir=' + S + 'bridge', '-cp', cp] + rest
args += ['--gameDir', I, '--username', 'FbTest', '--version', 'mcptest', '--width', '1600', '--height', '900']
q = lambda s: '"' + s.replace('\\', '\\\\') + '"'
open(S + 'args.txt', 'w', encoding='utf8').write('\n'.join(q(a) for a in args))
p = subprocess.Popen([build.JAVA + 'javaw.exe', '@' + S + 'args.txt'], cwd=I, stdout=open(S + 'out.log', 'w'), stderr=subprocess.STDOUT)
open(S + 'pid.txt', 'w').write(str(p.pid))
print('pid', p.pid)
# Out of the user's way: the window goes off the screen, without taking the keyboard
subprocess.Popen(['powershell', '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', S + 'hide.ps1', str(p.pid)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
