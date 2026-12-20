"""Ensaio do algoritmo por HTTP local sem AWS CLI, apenas nos dois simuladores."""
import json
import runpy
from urllib.request import Request, urlopen
from xml.etree import ElementTree
import migrar


def mock(side, op, bucket, *args):
    base = {"SRC": "http://origem:9090/", "DST": "http://destino:9090/"}[side] + "wiretest"

    def get(name):
        return args[args.index(name) + 1]

    if op == "create-bucket":
        urlopen(Request(base, method="PUT", data=b""), timeout=10).close()
        return {}
    if op == "list-objects-v2":
        with urlopen(base + "?list-type=2", timeout=10) as response:
            root = ElementTree.parse(response)
            return {"Contents": [{"Key": k.text} for k in root.findall(".//{*}Key")]}
    url = base + "/" + get("--key")
    if op == "put-object":
        info = json.loads(get("--cli-input-json")) if "--cli-input-json" in args else {
            "ContentType": get("--content-type"), "Metadata": {"category": "test"}}
        headers = {"Content-Type": info["ContentType"], "x-amz-meta-category": info["Metadata"]["category"]}
        data = migrar.Path(get("--body")).read_bytes()
        urlopen(Request(url, method="PUT", data=data, headers=headers), timeout=10).close()
        return {}
    if op != "get-object":
        raise ValueError(op)
    with urlopen(url, timeout=10) as response:
        migrar.Path(args[-1]).write_bytes(response.read())
        return {"ContentType": response.headers["Content-Type"],
                "Metadata": {"category": response.headers["x-amz-meta-category"]}}


migrar.api = mock
runpy.run_path("/doc/ensaio.py")
