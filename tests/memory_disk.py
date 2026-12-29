import io
import json
from pathlib import Path
from types import SimpleNamespace

from Backend.crypto import decrypt_bytes, encrypt_bytes
from Backend.shared_groups import SHARED_ROOT


class MemoryDisk:
    """Dropbox-like case-insensitive storage with conditional revision writes."""

    def __init__(self):
        self.files = {}
        self.folders = set()
        self.revision = 0
        self.fail = False
        self.before_upload = None
        self.after_download = None

    def mkdir(self, path):
        key = path.casefold()
        if key in self.folders:
            raise FileExistsError()
        self.folders.add(key)

    def exists(self, path):
        return path.casefold() in self.files or path.casefold() in self.folders

    def listdir(self, path):
        prefix = path.casefold().rstrip('/') + '/'
        return [SimpleNamespace(name=name[len(prefix):], type='file')
                for name in self.files if name.startswith(prefix) and '/' not in name[len(prefix):]]

    def upload(self, source, path, overwrite=False, revision=None):
        if self.fail:
            raise TimeoutError("private path")
        if self.before_upload:
            callback, self.before_upload = self.before_upload, None
            callback(path)
        key = path.casefold()
        if revision is not None:
            if key not in self.files or self.files[key][1] != revision:
                raise FileExistsError()
        elif not overwrite and key in self.files:
            raise FileExistsError()
        self.revision += 1
        payload = source.read() if hasattr(source, "read") else Path(source).read_bytes()
        self.files[key] = (payload, str(self.revision))

    def download(self, path, destination):
        if self.fail:
            raise TimeoutError("private path")
        try:
            payload, revision = self.files[path.casefold()]
        except KeyError:
            raise FileNotFoundError() from None
        destination.write(payload)
        if self.after_download:
            callback, self.after_download = self.after_download, None
            callback(path)
        return SimpleNamespace(rev=revision)

    def tasks(self, folder="Команда_пароль"):
        value = self.json(f"{SHARED_ROOT}/{folder}/tasks.json")
        return value["tasks"] if isinstance(value, dict) else value

    def json(self, path):
        return json.loads(decrypt_bytes(self.files[path.casefold()][0]))

    def put_json(self, path, value):
        self.upload(io.BytesIO(encrypt_bytes(json.dumps(value).encode("utf-8"))), path, overwrite=True)
