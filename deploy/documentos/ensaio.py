from migrar import api, migrate, os, Path, tempfile

for side, name in [("SRC", "origem"), ("DST", "destino")]:
    os.environ.update({side + "_ENDPOINT": "http://" + name + ":9090",
                       side + "_KEY": "mock", side + "_SECRET": "mock",
                       side + "_REGION": "us-east-1"})
    api(side, "create-bucket", "synthetic")


def check(copy=False):
    migrate("synthetic", "synthetic", copy)


def reject(reason, copy=False):
    try:
        check(copy)
    except ValueError as error:
        if reason in str(error):
            print("Bloqueado:", reason)
            return
        raise
    raise AssertionError(reason)


def write(side, key, content):
    with tempfile.TemporaryDirectory() as folder:
        path = Path(folder) / "pdf"
        path.write_bytes(content)
        api(side, "put-object", "synthetic", "--key", key, "--body", str(path),
            "--content-type", "application/pdf", "--metadata", "category=test")


reject("Origem vazia", True)
for key in ("empresa-a/contrato.pdf", "empresa-b/contrato.pdf"):
    write("SRC", key, b"%PDF-1.4\n" + key.encode() + b"\n%%EOF")
check(True)
check()
reject("Destino ocupado", True)
write("DST", key, b"corrupt")
reject("Conteúdo")
write("DST", key, b"%PDF-1.4\n" + key.encode() + b"\n%%EOF")
write("DST", "extra", b"extra")
reject("Inventário")
print("OK")
