#!/usr/bin/env python3
"""Package the pinned independent gallery-dl CLI and pure-Python dependencies into an Android asset.
Run at build time, never install arbitrary packages on the phone. Keep upstream metadata/licenses.
"""
import pathlib
import subprocess
import sys
import tempfile
import zipfile

VERSION = "1.32.22"

def build(destination):
    destination = pathlib.Path(destination).resolve()
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        modules = pathlib.Path(tmp) / "modules"
        subprocess.run([sys.executable, "-m", "pip", "--isolated", "--disable-pip-version-check",
                        "install", "--index-url", "https://pypi.org/simple", "--no-compile",
                        "--only-binary=:all:", "--platform", "any", "--python-version", "3.11",
                        "--implementation", "cp", "--abi", "none", "--target", str(modules),
                        f"gallery-dl=={VERSION}"], check=True)
        assert (modules / "gallery_dl" / "__main__.py").is_file()
        assert (modules / "requests" / "__init__.py").is_file()
        temp = destination.with_suffix(".tmp")
        try:
            with zipfile.ZipFile(temp, "w", zipfile.ZIP_DEFLATED) as archive:
                for file in sorted(modules.rglob("*")):
                    if not file.is_file() or "__pycache__" in file.parts:
                        continue
                    relative = file.relative_to(modules)
                    if relative.parts[0] == "bin":
                        continue
                    if file.suffix in {".so", ".pyd", ".dll", ".dylib"}:
                        raise RuntimeError(f"Unexpected native dependency: {relative}")
                    archive.write(file, relative.as_posix())
            temp.replace(destination)
        finally:
            temp.unlink(missing_ok=True)

if __name__ == "__main__":
    build(sys.argv[1])
