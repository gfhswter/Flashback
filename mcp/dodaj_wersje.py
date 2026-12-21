"""Puts a Flashback project into a TikTok, as its next version. The game may be running: its list notices the new version within a second.

python dodaj_wersje.py "<flashback folder>" "<project uuid>" "TT4: name" "what is in this version" [picture.png]

The TikTok is found by its name, or by its number (TT4) when it already has another name after the colon.
A project is in one TikTok at most. Nothing is deleted; the old tiktoks.json stays next to it as tiktoks.json.bak.
"""
import json, os, re, shutil, sys, uuid


def main():
    sys.stdout.reconfigure(encoding='utf8')
    folder, project, name, note = sys.argv[1].rstrip('/\\') + '/', str(uuid.UUID(sys.argv[2])), sys.argv[3].strip(), sys.argv[4].strip()
    if not os.path.exists(folder + f'projects/{project}/project.json'): sys.exit('No such project: ' + project)
    if len(note) > 80: sys.exit('The description can have 80 characters')
    file = folder + 'tiktoks.json'
    data = json.load(open(file, encoding='utf8')) if os.path.exists(file) else {'version': 1, 'tiktoks': [], 'review': []}
    for tiktok in data['tiktoks']:
        for version in tiktok['versions']:
            if version['project'] == project: sys.exit(f"Already there: {tiktok['name']}, version {version['number']}")
    number = re.match(r'TT\d+(?=:|$)', name)
    found = [t for t in data['tiktoks'] if t['name'].lower() == name.lower()] or \
            [t for t in data['tiktoks'] if number and re.match(re.escape(number.group()) + r'(?=:|$)', t['name'])]
    if found: tiktok = found[0]
    else:
        tiktok = {'id': str(uuid.uuid4()), 'name': name, 'versions': []}
        data['tiktoks'].append(tiktok)
    version = {'project': project, 'number': max([v['number'] for v in tiktok['versions']], default=0) + 1, 'note': note}
    tiktok['versions'].append(version)
    data['review'] = [r for r in data.get('review', []) if r != 'project:' + project]
    if os.path.exists(file): shutil.copy2(file, file + '.bak')
    with open(file + '.new', 'w', encoding='utf8') as f: json.dump(data, f, ensure_ascii=False, indent=2)
    os.replace(file + '.new', file)
    if len(sys.argv) > 5: shutil.copy(sys.argv[5], folder + f'projects/{project}/icon.png')
    print(f"{tiktok['name']}, version {version['number']}")


if __name__ == '__main__': main()
