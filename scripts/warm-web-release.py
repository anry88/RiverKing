#!/usr/bin/env python3
"""Warm only this revision's public RiverKing JS/CSS and one bounded fishing sound file. No network by default."""
import argparse
import hashlib
import json
import re
import time
import urllib.error
import urllib.parse
import urllib.request
import zlib
from html.parser import HTMLParser
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
WEB = 'src/main/resources/webapp'
MANIFEST = ROOT / 'src/main/web-build/artifact-checksums.txt'
BUNDLE = re.compile(r'/app/bundles/(game|vendor|theme|fishing)-([a-f0-9]{16})\.(js|css|mp3)\Z')
MAX_BYTES = 1024 * 1024
TIMEOUT = 6


def digest(data):
    return hashlib.sha256(data).hexdigest()


class BundleLinks(HTMLParser):
    def __init__(self, html):
        super().__init__()
        self.paths = {}
        self.feed(html.decode('utf-8'))
        self.close()

    def handle_starttag(self, tag, attrs):
        attrs = dict(attrs)
        value = attrs.get('src') if tag == 'script' else (
            attrs.get('href') if tag == 'link' and attrs.get('rel') == 'stylesheet' else None
        )
        if tag == 'meta' and attrs.get('name') == 'rk-fishing-audio':
            value = attrs.get('content')
        if not value or not value.startswith('/app/bundles/'):
            return
        match = BUNDLE.fullmatch(value)
        if not match:
            raise ValueError('unexpected bundle URL in app shell')
        kind, _, suffix = match.groups()
        if kind in self.paths or suffix != {'theme': 'css', 'fishing': 'mp3'}.get(kind, 'js'):
            raise ValueError('duplicate or unexpected bundle type')
        self.paths[kind] = value


def release():
    sums = {}
    for line in MANIFEST.read_text().splitlines():
        sha, source = line.split('  ', 1)
        if not re.fullmatch(r'[a-f0-9]{64}', sha) or source in sums:
            raise ValueError('invalid checksum manifest')
        sums[source] = sha
    shell = (ROOT / WEB / 'index.html').read_bytes()
    expected = sums[f'{WEB}/index.html']
    if digest(shell) != expected:
        raise ValueError('local HTML does not match release manifest')
    links = BundleLinks(shell).paths
    if set(links) != {'game', 'theme', 'vendor', 'fishing'}:
        raise ValueError('expected three public release bundles and one sound file')
    files = {}
    for url in links.values():
        source = WEB + url.removeprefix('/app')
        value = sums[source]
        payload = (ROOT / source).read_bytes()
        limit = 40 * 1024 if url.endswith('.mp3') else MAX_BYTES
        if len(payload) > limit or digest(payload) != value or not value.startswith(BUNDLE.fullmatch(url)[2]):
            raise ValueError('local bundle does not match checksum/size')
        files[url] = value
    return expected, files


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


def get(opener, url, encoding='identity'):
    start = time.monotonic()
    headers = {'Accept-Encoding': encoding, 'User-Agent': 'RiverKing-release-warm/1'}
    with opener.open(urllib.request.Request(url, headers=headers, method='GET'), timeout=TIMEOUT) as response:
        ttfb_ms = round((time.monotonic() - start) * 1000)
        if response.status != 200:
            raise ValueError(f'unexpected status {response.status}')
        # Bound compressed AND decoded bodies. Do not fetch private routes.
        raw = response.read(MAX_BYTES + 1)
        if len(raw) > MAX_BYTES:
            raise ValueError('response exceeds byte limit')
        encoding = response.headers.get('Content-Encoding', 'identity')
        if encoding == 'gzip':
            decoder = zlib.decompressobj(16 + zlib.MAX_WBITS)
            raw = decoder.decompress(raw, MAX_BYTES + 1)
            if not decoder.eof or decoder.unused_data or len(raw) > MAX_BYTES:
                raise ValueError('invalid or oversized decoded response')
        elif encoding != 'identity':
            raise ValueError('unsupported response content encoding')
        return raw, {
            'status': response.status, 'ttfb_ms': ttfb_ms,
            **{h.lower(): response.headers.get(h) for h in ('Age', 'Cache-Status', 'CF-Cache-Status', 'Vary', 'Content-Encoding')}
        }


def target(url):
    split = urllib.parse.urlsplit(url)
    if split.scheme != 'https' or not split.hostname or split.username or split.password or split.port or split.query or split.fragment:
        raise ValueError('expected an explicit HTTPS test entry without credentials, query, or fragment')
    if not split.path or split.path == '/':
        raise ValueError('expected the exact app entry path')
    return f'https://{split.netloc}', url


def warm(entry, expected_html, expected_bundles):
    origin, shell = target(entry)
    opener = urllib.request.build_opener(NoRedirect)
    health, _ = get(opener, origin + '/health')
    if health.strip() != b'OK':
        raise ValueError('health check is not OK')
    html, _ = get(opener, shell)
    if digest(html) != expected_html:
        raise ValueError('live HTML is not the expected revision; no bundles requested')
    result = []
    for bundle, expected in sorted(expected_bundles.items()):
        observations = []
        for _ in range(2):
            body, meta = get(opener, origin + bundle, 'gzip')
            if digest(body) != expected:
                raise ValueError(f'wrong bundle checksum for {bundle}')
            observations.append(meta)
        result.append({'path':bundle,'checks':observations})
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--test-entry', action='append', default=[], help='Verified, explicitly authorized HTTPS test URL; up to two')
    parser.add_argument('--execute-test', action='store_true', help='Send bounded GETs to the provided test entries; only Quick Tunnel test domains')
    args = parser.parse_args()
    if len(args.test_entry) > 2 or (args.execute_test and not args.test_entry):
        parser.error('provide one or two explicit test entries for network mode')
    try:
        html, assets = release()
        entries = list(dict.fromkeys(args.test_entry))
        for entry in entries:
            target(entry)
            host = urllib.parse.urlsplit(entry).hostname
            if args.execute_test and not re.fullmatch(r'[a-z0-9-]+\.trycloudflare\.com', host):
                raise ValueError('network mode is restricted to explicitly supplied Quick Tunnel test hosts')
        reports = []
        for entry in entries if args.execute_test else []:
            reports.append({'entry':entry,'bundles':warm(entry,html,assets)})
        print(json.dumps({'mode':'test' if args.execute_test else 'dry-run','html_sha256':html,'bundles':assets,'entries':entries,'results':reports}, indent=2))
    except (KeyError, OSError, ValueError) as exc:
        # Exit nonzero; callers may record a warning without aborting the release.
        parser.exit(1, f'Warm-up not completed: {exc}\n')


if __name__ == '__main__':
    main()

