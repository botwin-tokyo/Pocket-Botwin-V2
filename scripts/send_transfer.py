"""Durable, resumable sender for Archive Phone Transfer Hold; no Firebase or chat dependency."""
import argparse
import contextlib
import hashlib
import json
import os
from pathlib import Path
import re
import sys
import urllib.request
import urllib.error
from urllib.parse import urlsplit
import uuid

class TransferError(Exception):
    pass

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        raise TransferError('Redirect refused')

class Api:
    def __init__(self, base, key):
        u = urlsplit(base)
        if u.scheme != 'https' or not u.hostname or u.username or u.password or u.query or u.fragment:
            raise TransferError('Use a direct HTTPS API base without credentials or query')
        if not key or any(ord(c) < 33 or ord(c) > 126 for c in key):
            raise TransferError('Set ARCHIVE_TRANSFER_API_KEY securely')
        self.base, self.key = base.rstrip('/'), key
        self.opener = urllib.request.build_opener(NoRedirect)
    def call(self, path, method='GET', body=None, raw=None, headers=None):
        h = {'Authorization': 'Bearer ' + self.key, 'User-Agent': 'PocketBotwinTransfer/1.0',
             'Accept': 'application/json', 'Content-Type': 'application/json'}
        h.update(headers or {})
        data = raw if raw is not None else (json.dumps(body, ensure_ascii=False).encode() if body is not None else None)
        try:
            with self.opener.open(urllib.request.Request(self.base + path, data=data, headers=h, method=method), timeout=60) as r:
                payload = r.read(1048577)
                if len(payload) > 1048576: raise TransferError('Response exceeds bound')
                value = json.loads(payload)
                if value.get('ok') is not True: raise TransferError('Server rejected operation')
                return value['result']
        except urllib.error.HTTPError as e:
            if e.code == 404: raise TransferError('HTTP_404') from None
            raise TransferError('HTTP_' + str(e.code) + ': retry the SAME saved operation later') from None
        except (OSError, ValueError, KeyError):
            raise TransferError('Unconfirmed response: rerun with the SAME state file') from None

def ident(value):
    if not isinstance(value, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,128}', value):
        raise TransferError('Invalid server identifier')
    return value

def digest(path):
    h = hashlib.sha256()
    with path.open('rb') as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b''): h.update(chunk)
    return h.hexdigest()

def persist(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + '.tmp')
    with tmp.open('w', encoding='utf-8') as f:
        json.dump(value, f, ensure_ascii=False)
        f.flush(); os.fsync(f.fileno())
    if os.name != 'nt': os.chmod(tmp, 0o600)
    os.replace(tmp, path)

@contextlib.contextmanager
def lock(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.with_name(path.name + '.lock').open('a+b') as f:
        if f.tell() == 0: f.write(b'0'); f.flush()
        f.seek(0)
        try:
            if os.name == 'nt':
                import msvcrt
                msvcrt.locking(f.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError: raise TransferError('This operation is already running') from None
        try: yield
        finally:
            f.seek(0)
            if os.name == 'nt': msvcrt.locking(f.fileno(), msvcrt.LK_UNLCK, 1)
            else: fcntl.flock(f, fcntl.LOCK_UN)

def prepare_state(manifest, base):
    rows, files = [], []
    for index, entry in enumerate(manifest.get('files', [])):
        path = Path(entry['path']).expanduser().resolve(strict=True)
        if not path.is_file(): raise TransferError('Attachment is not a regular file')
        size = path.stat().st_size
        if size > 268435456: raise TransferError('Attachment exceeds 256 MiB')
        sha = digest(path)
        client_id = 'file-' + str(index)
        rows.append({'clientAttachmentId': client_id, 'filename': entry.get('filename', path.name),
                     'mediaType': entry.get('mediaType', 'application/octet-stream'), 'byteLength': size, 'sha256': sha})
        files.append({'clientAttachmentId': client_id, 'path': str(path), 'byteLength': size, 'sha256': sha})
    if len(rows) > 10 or sum(r['byteLength'] for r in rows) > 536870912: raise TransferError('Delivery exceeds limits')
    title = manifest.get('title', '')
    if not isinstance(title, str) or not title.strip() or len(title) > 200: raise TransferError('Supply a title of 1-200 characters')
    body = {'requestId': str(uuid.uuid4()), 'inboxId': ident(manifest.get('inboxId', 'main')),
            'senderLabel': manifest.get('senderLabel', 'Agent'), 'title': title,
            'message': manifest.get('message', ''), 'links': manifest.get('links', []),
            'attachments': rows, 'retentionDays': manifest.get('retentionDays', 30)}
    if not body['message'] and not body['links'] and not rows: raise TransferError('Supply a message, link or file')
    return {'version': 1, 'base': base.rstrip('/'), 'prepare': body, 'files': files}

def send(manifest, state_path, api):
    with lock(state_path):
        if state_path.exists():
            state = json.loads(state_path.read_text(encoding='utf-8'))
            if state.get('version') != 1 or state['base'] != api.base: raise TransferError('Saved operation belongs to another API')
        else:
            state = prepare_state(manifest, api.base)
            persist(state_path, state)  # before any mutation or uncertain network outcome
        request_id = ident(state['prepare']['requestId'])
        try:
            op = api.call('/operations/' + request_id)
            if op['state'] == 'ready': return op
            if op['state'] in ('expired', 'deleted'): raise TransferError('Original operation is terminal; it was not resent')
        except TransferError as e:
            if str(e) != 'HTTP_404': raise
        for file in state['files']:
            path = Path(file['path'])
            if path.stat().st_size != file['byteLength'] or digest(path) != file['sha256']:
                raise TransferError('Source changed; do not resume this operation with different bytes')
        caps = api.call('/capabilities')
        chunk_size = min(4194304, caps['limits']['chunkBytes'])
        if chunk_size < 1: raise TransferError('Invalid server chunk size')
        result = api.call('/deliveries/prepare', 'POST', state['prepare'])
        delivery = ident(result['deliveryId'])
        if result.get('state') == 'ready': return api.call('/operations/' + request_id)
        state['deliveryId'] = delivery
        state['attachmentIds'] = {x['clientAttachmentId']: ident(x['attachmentId']) for x in result['attachments']}
        persist(state_path, state)
        progress = api.call('/deliveries/' + delivery + '/uploads')
        offsets = {ident(x['attachmentId']): x['receivedBytes'] for x in progress['attachments']}
        for file in state['files']:
            attachment = state['attachmentIds'][file['clientAttachmentId']]
            offset = offsets[attachment]
            total = file['byteLength']
            if not isinstance(offset, int) or not 0 <= offset <= total: raise TransferError('Invalid acknowledged offset')
            with Path(file['path']).open('rb') as source:
                source.seek(offset)
                while offset < total:
                    chunk = source.read(min(chunk_size, total-offset))
                    if not chunk: raise TransferError('Source truncated')
                    reply = api.call('/deliveries/' + delivery + '/attachments/' + attachment + '/chunks', 'PUT', raw=chunk,
                        headers={'Content-Type': 'application/octet-stream', 'Content-Range': f'bytes {offset}-{offset+len(chunk)-1}/{total}',
                                 'X-Chunk-SHA256': hashlib.sha256(chunk).hexdigest()})
                    confirmed = reply['receivedBytes']
                    if confirmed != offset + len(chunk): raise TransferError('Unexpected upload offset; reconcile on next run')
                    offset = confirmed
        result = api.call('/deliveries/' + delivery + '/commit', 'POST', {'requestId': request_id})
        if result['state'] != 'ready': raise TransferError('Commit not confirmed; reconcile the original operation')
        state['committed'] = True
        persist(state_path, state)
        return result

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('action', choices=['send', 'status'])
    parser.add_argument('--manifest', type=Path)
    parser.add_argument('--state', type=Path, required=True, help='Private durable operation file outside source control')
    args = parser.parse_args()
    try:
        api = Api(os.environ.get('ARCHIVE_TRANSFER_API_URL', ''), os.environ.get('ARCHIVE_TRANSFER_API_KEY', ''))
        if args.action == 'status':
            state = json.loads(args.state.read_text(encoding='utf-8'))
            if state['base'] != api.base: raise TransferError('State belongs to another API')
            result = api.call('/operations/' + ident(state['prepare']['requestId']))
        else:
            if not args.state.exists() and args.manifest is None: raise TransferError('Supply --manifest for a new send')
            manifest = json.loads(args.manifest.read_text(encoding='utf-8-sig')) if args.manifest else {}
            result = send(manifest, args.state, api)
        # Only delivery state/ID, never content or credentials.
        print(json.dumps({'deliveryId': result.get('deliveryId'), 'state': result.get('state'),
                          'downloadedDevices': sum(bool(r.get('downloadedAt')) for r in result.get('receipts', [])),
                          'openedDevices': sum(bool(r.get('openedAt')) for r in result.get('receipts', []))}))
    except (TransferError, OSError, ValueError, KeyError) as error:
        print(str(error) if isinstance(error, TransferError) else 'Local operation failed; preserve the same state file and inspect privately', file=sys.stderr)
        return 1
    return 0

if __name__ == '__main__': sys.exit(main())
