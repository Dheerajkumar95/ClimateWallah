"""Divide the Nginx file of the FastAPI site, so that one link decides what the public address shows.

  divide.py SITE_FILE PORT PART_FILE LINK

The server block that sends requests to PORT keeps its addresses and certificate. Every other statement of it goes to PART_FILE
without a change, and "include LINK;" takes its place. The new site file is printed.
"""
import re
import sys
from pathlib import Path

KEEP = re.compile(r'(listen|server_name|ssl_\w+|http2)\b|include\s+\S*letsencrypt')


def statements(text):
    """Split into statements. A comment belongs to the statement after it, or to the one before it on the same line."""
    found, start, depth, at = [], 0, 0, 0
    while at < len(text):
        char = text[at]
        if char == '#':
            at = text.find('\n', at) % (len(text) + 1)
            continue
        if char in '"\'':
            at += 1
            while text[at] != char:
                at += 2 if text[at] == '\\' else 1
        elif text.startswith('${', at):
            at = text.index('}', at)
        elif char == '{':
            depth += 1
        elif char == '}' and depth or char == ';' and not depth:
            if char == '}':
                depth -= 1
            if not depth:
                end = at + 1
                rest = re.compile(r'[ \t]*#[^\n]*').match(text, end)
                end = rest.end() if rest else end
                found.append(text[start:end])
                start = at = end
                continue
        at += 1
    if depth:
        sys.exit('The braces of the site file do not match')
    return found, text[start:]


def bare(text):
    return re.sub(r'^(\s*#[^\n]*\n|\s)*', '', text)


def main():
    site, port, part, link = Path(sys.argv[1]).read_text(), *sys.argv[2:]
    blocks, tail = statements(site)
    mine = [b for b in blocks if re.match(r'server\s*{', bare(b)) and re.search(rf'proxy_pass\s+http://(127\.0\.0\.1|localhost):{port}\b', b)]
    if len(mine) != 1:
        sys.exit(f'Found {len(mine)} server blocks for port {port}. Expected one')
    block = mine[0]
    opened, closed = block.index('{', block.index(bare(block))), block.rindex('}')
    inside, rest = statements(block[opened + 1:closed])
    keep = [s for s in inside if KEEP.match(bare(s))]
    move = [s for s in inside if not KEEP.match(bare(s))]
    if not any(re.match(r'server_name\b', bare(s)) for s in keep) or not any(re.match(r'location\b', bare(s)) for s in move):
        sys.exit('The server block has no name or no location')
    Path(part).write_text('# The FastAPI site, as it was in the site file of this machine.' + ''.join(move) + rest.rstrip() + '\n')
    new = block[:opened + 1] + ''.join(keep) + f'\n    # fastapi.conf, java.conf or maintenance.conf. deploy/docker/host/switch changes it.\n    include {link};\n' + block[closed:]
    print(''.join(new if b is block else b for b in blocks) + tail, end='')


if __name__ == '__main__':
    main()
