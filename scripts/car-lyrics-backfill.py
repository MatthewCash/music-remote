#!/usr/bin/env python3
"""Backfill timed lyrics for the car test app over USB, without fetching audio."""
import argparse
import json
import re
import subprocess
import tempfile
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path


def key(text):
    return ''.join(c for c in unicodedata.normalize('NFKC', text).casefold() if c.isalnum())


def lookup(track):
    query = urllib.parse.urlencode(dict(track_name=track['title'], artist_name=track['artist'], duration=track['durationSeconds']))
    req = urllib.request.Request('https://lrclib.net/api/get?' + query, headers={'User-Agent': 'Music Remote Car Lyrics Backfill'})
    with urllib.request.urlopen(req, timeout=8) as response:
        result = json.loads(response.read(500_000))
    if (key(result['trackName']) != key(track['title']) or key(result['artistName']) != key(track['artist'])
            or abs(result['duration'] - track['durationSeconds']) > 2):
        return None
    lines = []
    for line in (result.get('syncedLyrics') or '').splitlines():
        match = re.fullmatch(r'\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?\]\s*(.*)', line)
        if match:
            minute, second, frac, text = match.groups()
            lines.append([int(minute)*60000 + int(second)*1000 + int((frac or '').ljust(3,'0')), -1, text])
    if len(lines) >= 3 and lines[-1][0] <= (track['durationSeconds'] + 2) * 1000:
        return dict(provider='LRCLIB', lines=sorted(lines, key=lambda x: x[0]))
    return None


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('serial')
    cli.add_argument('--limit', type=int)
    cli.add_argument('--first', action='append', default=[])
    args = cli.parse_args()
    adb = ['build/android-sdk/platform-tools/adb', '-s', args.serial]
    directory = '/sdcard/Android/data/app.morphe.remote.music/files/Music/Morphe'
    listing = subprocess.check_output(adb + ['shell', 'ls', '-1', directory], text=True).splitlines()
    filenames = set(listing)
    candidates = [name[:-5] for name in listing if re.fullmatch(r'[A-Za-z0-9_-]{11}\.json', name)
                  and name[:-5] + '.lyrics.json' not in filenames
                  and any(name[:-5] + ext in filenames for ext in ('.webm', '.m4a'))]
    candidates.sort(key=lambda id: (id not in args.first, id))
    candidates = candidates[:args.limit]
    matched = unavailable = failed = 0
    with tempfile.TemporaryDirectory() as tmp:
        local = Path(tmp) / 'lyrics.json'
        for id in candidates:
            try:
                raw = subprocess.check_output(adb + ['shell', 'cat', f'{directory}/{id}.json'], text=True)
                data = lookup(json.loads(raw))
                if data:
                    local.write_text(json.dumps(data, ensure_ascii=False), encoding='utf-8')
                    dest = f'{directory}/{id}.lyrics.json'
                    subprocess.run(adb + ['push', str(local), dest + '.usb-part'], check=True, capture_output=True)
                    subprocess.run(adb + ['shell', f'mv -n {dest}.usb-part {dest}; rm -f {dest}.usb-part'], check=True)
                    matched += 1
                else:
                    unavailable += 1
            except urllib.error.HTTPError as error:
                if error.code == 404: unavailable += 1
                elif error.code == 429: break
                else: failed += 1
            except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError):
                failed += 1
            time.sleep(.2)
    print(f'{matched} synced lyrics saved; {unavailable} without an exact timed match; {failed} lookup errors')


if __name__ == '__main__':
    main()
