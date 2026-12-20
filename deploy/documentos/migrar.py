"""Migração de objetos correntes S3, com origem congelada e destino privado exclusivo."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile


def api(side, operation, bucket, *args):
    endpoint = os.environ[side + "_ENDPOINT"]
    if not endpoint.startswith("https://") and endpoint not in (
        "http://origem:9090", "http://destino:9090"
    ):
        raise ValueError("Endpoint inseguro")
    env = dict(os.environ, AWS_ACCESS_KEY_ID=os.environ[side + "_KEY"],
               AWS_SECRET_ACCESS_KEY=os.environ[side + "_SECRET"],
               AWS_DEFAULT_REGION=os.environ[side + "_REGION"],
               AWS_EC2_METADATA_DISABLED="true", AWS_PAGER="")
    env.pop("AWS_SESSION_TOKEN", None)
    result = subprocess.run(
        ["aws", "--endpoint-url", endpoint, "--output", "json", "s3api",
         operation, "--bucket", bucket, *args], env=env, capture_output=True)
    if result.returncode:
        raise RuntimeError(f"{side}: falha S3 em {operation}")
    return json.loads(result.stdout or b"{}")


def keys(side, bucket):
    return {obj["Key"] for obj in api(side, "list-objects-v2", bucket).get("Contents", [])}


HEADERS = ("ContentType", "ContentDisposition", "ContentEncoding", "CacheControl", "ContentLanguage")


def read(side, bucket, key, path):
    info = api(side, "get-object", bucket, "--key", key, str(path))
    with path.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    metadata = {name: info[name] for name in HEADERS if name in info}
    metadata["Metadata"] = info.get("Metadata", {})
    return digest, metadata


def migrate(source, target, copy):
    initial = keys("SRC", source)
    if not initial:
        raise ValueError("Origem vazia exige revisão")
    if copy and keys("DST", target):
        raise ValueError("Destino ocupado")
    size = 0
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "object"
        for key in sorted(initial):
            expected = read("SRC", source, key, path)
            size += path.stat().st_size
            if copy:
                api("DST", "put-object", target, "--key", key, "--body", str(path),
                    "--if-none-match", "*", "--cli-input-json", json.dumps(expected[1]))
            path.unlink()
            if read("DST", target, key, path) != expected:
                raise ValueError("Conteúdo ou metadados divergentes")
            path.unlink()
    if initial != keys("DST", target) or initial != keys("SRC", source):
        raise ValueError("Inventário divergente")
    print(json.dumps({"objetos": len(initial), "bytes": size, "sha256_metadados": "ok"}))


if __name__ == "__main__":
    if len(sys.argv) != 4 or sys.argv[1] not in ("copiar", "validar"):
        sys.exit("migrar.py copiar|validar bucket-origem bucket-destino")
    migrate(sys.argv[2], sys.argv[3], sys.argv[1] == "copiar")
