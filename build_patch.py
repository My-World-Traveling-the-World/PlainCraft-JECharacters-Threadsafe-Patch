from __future__ import annotations

import json
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path


PROJECT_DIR = Path(__file__).resolve().parent
GAME_DIR = Path(r"D:\minecraft\Plain Craft Launcher 2\.minecraft\versions\【云游四海】WAYFARING")
ARCHIVED_GAME_DIR = Path(r"D:\minecraft\Plain Craft Launcher 2\.minecraft\versions\1.6-RC1")
MINECRAFT_DIR = GAME_DIR.parents[1]
LIBRARIES_DIR = MINECRAFT_DIR / "libraries"
SOURCE_JAR_NAME = "[通用拼音搜索] jecharacters-1.21-fabric-4.5.23+plaincraft.1.jar"
SOURCE_JAR_CANDIDATES = (
    GAME_DIR / "mods" / SOURCE_JAR_NAME,
    ARCHIVED_GAME_DIR / "mods" / SOURCE_JAR_NAME,
)
PATCH_VERSION = "4.5.23+plaincraft.2"
OUTPUT_NAME = f"[通用拼音搜索] jecharacters-1.21-fabric-{PATCH_VERSION}.jar"
OUTPUT_JAR = PROJECT_DIR / "build" / OUTPUT_NAME
MAIN_SOURCE = PROJECT_DIR / "src" / "main" / "java" / "me" / "towdium" / "jecharacters" / "mixin" / "MixinTransformerHook.java"
TEST_SOURCE = PROJECT_DIR / "src" / "test" / "java" / "me" / "towdium" / "jecharacters" / "mixin" / "ThreadSafetySmokeTest.java"
CLASS_ENTRY = "me/towdium/jecharacters/mixin/MixinTransformerHook.class"


def source_jar_path() -> Path:
    for candidate in SOURCE_JAR_CANDIDATES:
        if candidate.is_file():
            return candidate
    raise FileNotFoundError("Unable to find the original JECharacters 4.5.23 JAR")


def require_file(path: Path) -> Path:
    if not path.is_file():
        raise FileNotFoundError(path)
    return path


def find_java_tool(name: str) -> Path:
    configured_bins = (
        GAME_DIR / "java25" / "java-runtime-epsilon" / "bin",
        Path(r"C:\Program Files\Java\jdk-25.0.3\bin"),
        Path(r"C:\Program Files\Java\jdk-21\bin"),
    )
    for configured_bin in configured_bins:
        configured = configured_bin / f"{name}.exe"
        if configured.is_file():
            return configured
    discovered = shutil.which(name)
    if discovered:
        return Path(discovered)
    raise FileNotFoundError(f"Unable to find {name}")


def dependency_paths() -> dict[str, Path]:
    return {
        "mixin": require_file(LIBRARIES_DIR / "net" / "fabricmc" / "sponge-mixin" / "0.17.3+mixin.0.8.7" / "sponge-mixin-0.17.3+mixin.0.8.7.jar"),
        "asm": require_file(LIBRARIES_DIR / "org" / "ow2" / "asm" / "asm" / "9.10.1" / "asm-9.10.1.jar"),
        "asm_tree": require_file(LIBRARIES_DIR / "org" / "ow2" / "asm" / "asm-tree" / "9.10.1" / "asm-tree-9.10.1.jar"),
        "asm_analysis": require_file(LIBRARIES_DIR / "org" / "ow2" / "asm" / "asm-analysis" / "9.10.1" / "asm-analysis-9.10.1.jar"),
        "asm_commons": require_file(LIBRARIES_DIR / "org" / "ow2" / "asm" / "asm-commons" / "9.10.1" / "asm-commons-9.10.1.jar"),
        "asm_util": require_file(LIBRARIES_DIR / "org" / "ow2" / "asm" / "asm-util" / "9.10.1" / "asm-util-9.10.1.jar"),
        "gson": require_file(LIBRARIES_DIR / "com" / "google" / "code" / "gson" / "gson" / "2.10.1" / "gson-2.10.1.jar"),
        "log4j_api": require_file(LIBRARIES_DIR / "org" / "apache" / "logging" / "log4j" / "log4j-api" / "2.22.1" / "log4j-api-2.22.1.jar"),
        "log4j_core": require_file(LIBRARIES_DIR / "org" / "apache" / "logging" / "log4j" / "log4j-core" / "2.22.1" / "log4j-core-2.22.1.jar"),
    }


def compile_sources(dependencies: dict[str, Path]) -> tuple[Path, Path]:
    javac = find_java_tool("javac")
    build_dir = PROJECT_DIR / "build"
    main_classes = build_dir / "classes" / "main"
    test_classes = build_dir / "classes" / "test"
    shutil.rmtree(build_dir, ignore_errors=True)
    main_classes.mkdir(parents=True)
    test_classes.mkdir(parents=True)

    compile_classpath = [source_jar_path(), *dependencies.values()]
    subprocess.run(
        [
            str(javac),
            "--release",
            "21",
            "-encoding",
            "UTF-8",
            "-cp",
            os.pathsep.join(map(str, compile_classpath)),
            "-d",
            str(main_classes),
            str(MAIN_SOURCE),
        ],
        check=True,
    )
    return main_classes, test_classes


def clone_zip_info(source: zipfile.ZipInfo, filename: str | None = None) -> zipfile.ZipInfo:
    target = zipfile.ZipInfo(filename or source.filename, source.date_time)
    target.compress_type = source.compress_type
    target.comment = source.comment
    target.extra = source.extra
    target.create_system = source.create_system
    target.create_version = source.create_version
    target.extract_version = source.extract_version
    target.flag_bits = source.flag_bits
    target.volume = source.volume
    target.internal_attr = source.internal_attr
    target.external_attr = source.external_attr
    return target


def build_jar(main_classes: Path) -> None:
    compiled_class = require_file(main_classes / Path(CLASS_ENTRY))
    OUTPUT_JAR.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(source_jar_path(), "r") as source_zip:
        metadata = json.loads(source_zip.read("fabric.mod.json"))
        metadata["version"] = PATCH_VERSION
        base_description = metadata.get("description", "").split(" PlainCraft patch:", 1)[0].rstrip()
        metadata["description"] = (
            base_description
            + " PlainCraft patch: thread-local recursion state, guaranteed cleanup, and serialized class transformation."
        )
        metadata_bytes = (json.dumps(metadata, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        metadata_info = source_zip.getinfo("fabric.mod.json")

        with zipfile.ZipFile(OUTPUT_JAR, "w") as output_zip:
            for entry in source_zip.infolist():
                if entry.filename in {CLASS_ENTRY, "fabric.mod.json"}:
                    continue
                output_zip.writestr(clone_zip_info(entry), source_zip.read(entry.filename))
            output_zip.writestr(clone_zip_info(metadata_info), metadata_bytes)
            output_zip.write(compiled_class, CLASS_ENTRY, compress_type=zipfile.ZIP_DEFLATED)

    with zipfile.ZipFile(OUTPUT_JAR, "r") as output_zip:
        failed_entry = output_zip.testzip()
        if failed_entry is not None:
            raise RuntimeError(f"Corrupt ZIP entry: {failed_entry}")
        if json.loads(output_zip.read("fabric.mod.json"))["version"] != PATCH_VERSION:
            raise RuntimeError("Patched version metadata was not written")


def compile_and_run_test(test_classes: Path, dependencies: dict[str, Path]) -> None:
    javac = find_java_tool("javac")
    java = find_java_tool("java")
    test_classpath = [OUTPUT_JAR, *dependencies.values()]
    subprocess.run(
        [
            str(javac),
            "--release",
            "21",
            "-encoding",
            "UTF-8",
            "-cp",
            os.pathsep.join(map(str, test_classpath)),
            "-d",
            str(test_classes),
            str(TEST_SOURCE),
        ],
        check=True,
    )
    subprocess.run(
        [
            str(java),
            "-cp",
            os.pathsep.join(map(str, [test_classes, *test_classpath])),
            "me.towdium.jecharacters.mixin.ThreadSafetySmokeTest",
        ],
        check=True,
    )


def main() -> int:
    source_jar_path()
    require_file(MAIN_SOURCE)
    require_file(TEST_SOURCE)
    dependencies = dependency_paths()
    main_classes, test_classes = compile_sources(dependencies)
    build_jar(main_classes)
    compile_and_run_test(test_classes, dependencies)
    print(OUTPUT_JAR)
    return 0


if __name__ == "__main__":
    sys.exit(main())
