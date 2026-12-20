"""Builds the mod into build/. With --install it also goes into the Prism instance (the game has to be closed).

Compiles against the Flashback jar that is installed in the instance, so it fits exactly what runs there.
"""
import glob, json, os, shutil, subprocess, sys, zipfile

HERE = os.path.dirname(os.path.abspath(__file__)).replace('\\', '/') + '/'
PRISM = os.environ['APPDATA'].replace('\\', '/') + '/PrismLauncher/'
JAVA = PRISM + 'java/java-runtime-epsilon/bin/'
MODS = PRISM + 'instances/26.2 Flashback 3.0/minecraft/mods/'
FLASHBACK = 'F:/PROJEKTY MC/flashback-3.0/'
VERSION = json.load(open(HERE + 'mod/fabric.mod.json', encoding='utf-8'))['version']
JAR = HERE + f'build/mcp-flashback-{VERSION}.jar'


def launch():
    command = json.load(open('F:/PROJEKTY MC/fb-autoexport/launch/launch-26.2.json', encoding='utf-8-sig'))['commandLine']
    return command, command[command.index('-cp') + 1]


def flashback_jar():
    jars = [jar for jar in glob.glob(MODS + '*.jar') if os.path.basename(jar).lower().startswith('flashback')]
    if not jars:
        sys.exit('There is no Flashback in ' + MODS)
    return max(jars, key=os.path.getmtime)


def build():
    out = HERE + 'build/classes'
    shutil.rmtree(out, ignore_errors=True)
    os.makedirs(out)
    minecraft = max(glob.glob(FLASHBACK + '.gradle/loom-cache/minecraftMaven/net/minecraft/*/26.2/*26.2.jar'), key=os.path.getmtime)
    classpath = [minecraft, flashback_jar(), launch()[1]] + glob.glob('F:/PROJEKTY MC/flashback-3.0-test/apijars/*.jar')
    quote = lambda text: '"' + text.replace('\\', '\\\\') + '"'
    arguments = ['-nowarn', '-encoding', 'UTF-8', '-d', quote(out), '-cp', quote(';'.join(classpath))]
    arguments += [quote(source) for source in glob.glob(HERE + 'mod/src/flashbackmcp/*.java')]
    with open(HERE + 'build/javac.txt', 'w', encoding='utf-8') as file:
        file.write('\n'.join(arguments))
    if subprocess.run([JAVA + 'javac.exe', '@' + HERE + 'build/javac.txt']).returncode:
        sys.exit('Compiling failed')
    with zipfile.ZipFile(JAR, 'w', zipfile.ZIP_DEFLATED) as jar:
        jar.write(HERE + 'mod/fabric.mod.json', 'fabric.mod.json')
        for file in glob.glob(out + '/**/*.class', recursive=True):
            jar.write(file, os.path.relpath(file, out).replace('\\', '/'))
    print('Built', JAR)


def install():
    target = MODS + os.path.basename(JAR)
    shutil.copyfile(JAR, target + '.new')
    try:
        for old in glob.glob(MODS + 'mcp-flashback-*.jar'):
            os.remove(old)
        os.replace(target + '.new', target)
    except PermissionError:
        os.remove(target + '.new')
        sys.exit('The game is running and holds the old file. Close it and run this again.')
    print('Installed', target)


if __name__ == '__main__':
    build()
    if '--install' in sys.argv:
        install()
