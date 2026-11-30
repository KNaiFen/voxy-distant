"""Verify the packaged 1.21.1 mod and transform each enabled target with Sponge Mixin.

Run :1.21.1-neoforge:build :1.21.1-neoforge:writeMixinClasspath
and :railways-compat:1.21.1-neoforge:build first. Pass the real Create distribution
JAR as --create (the same file as -PcreateJar when building from a local pack).
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import tempfile
import tomllib
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
VARIANT = Path("versions/1.21.1-neoforge/build")


def product(directory, template):
    return next((directory / "libs").glob(template))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--create", type=Path, required=True)
    parser.add_argument("--platform", default="windows", choices=("windows", "linux", "macos-arm64"))
    args = parser.parse_args()
    distant = product(ROOT / VARIANT, f"voxy-distant-*-neoforge-1.21.1-{args.platform}.jar")
    railways = product(ROOT / "railways-compat" / VARIANT, "noxy-railways-compat-*-neoforge-1.21.1.jar")
    with ZipFile(distant) as jar:
        metadata = jar.read("META-INF/neoforge.mods.toml").decode()
        assert "${" not in metadata and tomllib.loads(metadata)["mixins"] == [{"config": "voxy_distant.mixins.json"}]
        raw = jar.read("voxy_distant.mixins.json")
        config = json.loads(raw)
        assert config["required"] and config["injectors"]["defaultRequire"] == 1
        assert "refmap" not in config and b"//?" not in raw
    with ZipFile(railways) as jar:
        raw = jar.read("META-INF/neoforge.mods.toml").decode()
        metadata = tomllib.loads(raw)
        assert "${" not in raw and metadata["mods"][0]["modId"] == "noxy_railways_compat"
        assert {x["modId"] for x in metadata["dependencies"]["noxy_railways_compat"]} == {
            "minecraft", "neoforge", "create", "railways", "voxy", "voxy_distant"}
        for name in ("RailwaysCompat", "RailwaysBogeys", "RailwaysBogeyModel"):
            assert f"dev/voxydistant/railways/{name}.class" in jar.namelist()
    print("RAILWAYS_ARTIFACT_PASS " + railways.name, flush=True)

    classpath = (ROOT / VARIANT / "mixin-classpath.txt").read_text(encoding="utf-8").strip().split(os.pathsep)
    java = Path(os.environ["JAVA_HOME"]) / "bin" if "JAVA_HOME" in os.environ else Path()
    with tempfile.TemporaryDirectory(dir=ROOT / VARIANT) as tmp:
        cp = os.pathsep.join(dict.fromkeys(map(str, (tmp, distant, args.create.resolve(), *classpath))))
        subprocess.run([java / "javac", "-encoding", "UTF-8", "-proc:none", "-cp", cp,
                        "-d", tmp, ROOT / "tools/NeoForgeMixinCheck.java"], check=True, cwd=tmp)
        subprocess.run([java / "java", "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED", "-cp", cp, "NeoForgeMixinCheck", args.create.resolve()], check=True, cwd=tmp)


if __name__ == "__main__":
    main()
