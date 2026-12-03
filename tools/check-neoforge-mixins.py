"""Verify the packaged 1.21.1 mod and transform each enabled target with Sponge Mixin.

Run :1.21.1-neoforge:build :1.21.1-neoforge:writeMixinClasspath
and :railways-compat:1.21.1-neoforge:build first. Pass the real Create distribution
JAR as --create (the same file as -PcreateJar when building from a local pack).
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import tomllib
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
VARIANT = Path("versions/1.21.1-neoforge/build")


def product(build, name, classifier=""):
    props = (build.parent / "gradle.properties").read_text(encoding="utf-8")
    version, = (line.split("=", 1)[1].strip() for line in props.splitlines() if line.startswith("modVersion="))
    return build / "libs" / f"{name}-{version}-neoforge-1.21.1{classifier}.jar"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--create", type=Path, required=True)
    parser.add_argument("--distant", type=Path)
    parser.add_argument("--railways", type=Path)
    parser.add_argument("--sable", type=Path)
    parser.add_argument("--platform", default="windows", choices=("windows", "linux", "macos-arm64"))
    args = parser.parse_args()
    distant = (args.distant or product(ROOT / VARIANT, "voxy-distant", "-" + args.platform)).resolve()
    railways = (args.railways or product(ROOT / "railways-compat" / VARIANT, "noxy-railways-compat")).resolve()
    dependencies = [args.create.resolve()]
    if args.sable:
        dependencies.append(args.sable.resolve())
    for path in (distant, railways, *dependencies):
        with path.open("rb") as jar:
            print(f"JAR {path.name} SHA-256 {hashlib.file_digest(jar, 'sha256').hexdigest()}", flush=True)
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
        cp = os.pathsep.join(dict.fromkeys(map(str, (tmp, distant, *dependencies, *classpath))))
        subprocess.run([java / "javac", "-encoding", "UTF-8", "-proc:none", "-cp", cp,
                        "-d", tmp, ROOT / "tools/NeoForgeMixinCheck.java"], check=True, cwd=tmp)
        subprocess.run([java / "java", "--add-opens=java.base/java.lang.invoke=ALL-UNNAMED", "-cp", cp,
                        "NeoForgeMixinCheck", *dependencies], check=True, cwd=tmp)


if __name__ == "__main__":
    main()
