import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location('sender', ROOT / 'scripts/send_transfer.py')
sender = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sender)

class FakeApi:
    base = 'https://archive.example/phone-transfer/v1'
    def __init__(self):
        self.prepared = None; self.offset = 0; self.data = b''; self.commits = 0; self.lose_reply = True
    def call(self, path, method='GET', body=None, raw=None, headers=None):
        if path.startswith('/operations/'):
            if self.prepared is None: raise sender.TransferError('HTTP_404')
            return {'deliveryId': 'delivery', 'state': 'ready' if self.commits else 'uploading'}
        if path == '/capabilities': return {'limits': {'chunkBytes': 4}}
        if path == '/deliveries/prepare':
            if self.prepared is not None: assert self.prepared == body
            self.prepared = body
            return {'deliveryId': 'delivery', 'state': 'uploading', 'attachments': [{'clientAttachmentId': 'file-0', 'attachmentId': 'attachment'}]}
        if path.endswith('/uploads'): return {'attachments': [{'attachmentId': 'attachment', 'receivedBytes': self.offset}]}
        if path.endswith('/chunks'):
            assert headers['Content-Range'].startswith('bytes ' + str(self.offset) + '-')
            self.data += raw; self.offset += len(raw)
            if self.lose_reply:
                self.lose_reply = False
                raise sender.TransferError('Unconfirmed response')
            return {'receivedBytes': self.offset}
        if path.endswith('/commit'):
            assert body['requestId'] == self.prepared['requestId']
            self.commits += 1
            return {'deliveryId': 'delivery', 'state': 'ready'}
        raise AssertionError(path)

class SenderTests(unittest.TestCase):
    def test_lost_chunk_response_resumes_same_operation_without_duplicate_bytes(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'input.txt'; path.write_bytes(b'synthetic report')
            state = Path(folder) / 'private-state.json'
            api = FakeApi(); manifest = {'title': 'Synthetic', 'files': [{'path': str(path)}]}
            with self.assertRaises(sender.TransferError): sender.send(manifest, state, api)
            request_id = json.loads(state.read_text())['prepare']['requestId']
            result = sender.send({}, state, api)
            self.assertEqual('ready', result['state']); self.assertEqual(path.read_bytes(), api.data)
            self.assertEqual(request_id, api.prepared['requestId'])
            sender.send({}, state, api); self.assertEqual(1, api.commits)
    def test_changed_source_is_not_resumed(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'input.txt'; path.write_bytes(b'old content')
            state = Path(folder) / 'private-state.json'; api = FakeApi()
            with self.assertRaises(sender.TransferError): sender.send({'title': 'Synthetic', 'files': [{'path': str(path)}]}, state, api)
            path.write_bytes(b'new content')
            with self.assertRaisesRegex(sender.TransferError, 'Source changed'): sender.send({}, state, api)
            self.assertEqual(0, api.commits)
    def test_rejects_redirect_and_insecure_origin(self):
        with self.assertRaises(sender.TransferError): sender.Api('http://example.org', 'synthetic')
        with self.assertRaises(sender.TransferError): sender.NoRedirect().redirect_request(None, None, None, None, None, None)

if __name__ == '__main__': unittest.main()
