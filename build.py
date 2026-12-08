"""Build Caro-Kann for Windows x64 from the pinned IntelliJ OSS distribution."""

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import tempfile
from urllib.request import urlopen
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent
CACHE = ROOT / ".build"
VERSION = "0.1.1"
PLATFORM = "262.8665.337"
JBR = "jbrsdk-25.0.3-windows-x64-b508.16"
KOTLIN = "2.3.20"
JB_REPOSITORY = "https://www.jetbrains.com/intellij-repository/releases"
MAVEN_CENTRAL = "https://repo.maven.apache.org/maven2"
COMPILER_FILES = [
    ("org.jetbrains.kotlin", "kotlin-compiler-embeddable", KOTLIN, "976f989d0b5f5d80e8e8a8ad4b73da0bfc27fdd965b9fa38362b2be79ecc1337"),
    ("org.jetbrains.kotlin", "kotlin-daemon-embeddable", KOTLIN, "8870bab840b8087c96c4ddc06088b4aedf5131c408af3674306304f1f96af3f4"),
    ("org.jetbrains.kotlin", "kotlin-stdlib", KOTLIN, "0ae12504a5040ebaf37703908483420d1a5624dd1d93f357665f8c77c848a01e"),
    ("org.jetbrains.kotlin", "kotlin-script-runtime", KOTLIN, "6fcdb7da6e65cf8cc43e5aabab94bdcc48825e7933686f8a1bf694eb88f8e00e"),
    ("org.jetbrains.kotlin", "kotlin-reflect", "1.6.10", "3277ac102ae17aad10a55abec75ff5696c8d109790396434b496e75087854203"),
    ("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.8.0", "9860906a1937490bf5f3b06d2f0e10ef451e65b95b269f22daf68a3d1f5065c5"),
    ("org.jetbrains", "annotations", "26.0.2", "2037be378980d3ba9333e97955f3b2cde392aa124d04ca73ce2eee6657199297"),
]
INNO = ("6.7.4", "a549929319f9120716677c685535ca4671e4b937b5fdc87e2585f32d8eb30e8c")


def download(url, target, expected):
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.exists():
        with target.open("rb") as archive:
            if hashlib.file_digest(archive, "sha256").hexdigest() == expected:
                return target
    print(f"Downloading {target.name}", flush=True)
    temporary = target.with_name(target.name + ".partial")
    with urlopen(url, timeout=90) as source, temporary.open("wb") as output:
        shutil.copyfileobj(source, output, 1024 * 1024)
    with temporary.open("rb") as archive:
        if hashlib.file_digest(archive, "sha256").hexdigest() != expected:
            raise ValueError(f"Checksum mismatch for {target.name}")
    temporary.replace(target)
    return target


def prepare():
    downloads = CACHE / "downloads"
    artifact = f"ideaIC-{PLATFORM}.zip"
    original_archive = CACHE / artifact
    if original_archive.exists() and not (downloads / artifact).exists():
        original_archive.replace(downloads / artifact)
    platform = CACHE / "platform"
    archive = download(
        f"{JB_REPOSITORY}/com/jetbrains/intellij/idea/ideaIC/{PLATFORM}/{artifact}", downloads / artifact,
        "c4b7b49df71265ba83831e2c8094515246b62507e4c268d023d998c5905710e4",
    )
    platform_ready = CACHE / "platform.ready"
    if not platform_ready.exists():
        print("Extracting IntelliJ Platform", flush=True)
        with zipfile.ZipFile(archive) as bundle:
            bundle.extractall(platform)
        platform_ready.touch()
    jbr_archive = download(
        f"https://cache-redirector.jetbrains.com/intellij-jbr/{JBR}.tar.gz", downloads / f"{JBR}.tar.gz",
        "03403710c5f13e87551c088ed7428c036f77ec32e547a8da03956a9f9362092a",
    )
    runtime = CACHE / "jbr" / JBR
    runtime_ready = CACHE / "jbr.ready"
    if not runtime_ready.exists():
        print("Extracting JetBrains Runtime", flush=True)
        with tarfile.open(jbr_archive) as bundle:
            bundle.extractall(runtime.parent, filter="data")
        runtime_ready.touch()
    compiler_files = []
    for group, artifact, version, checksum in COMPILER_FILES:
        name = f"{artifact}-{version}.jar"
        url = f"{MAVEN_CENTRAL}/{group.replace('.', '/')}/{artifact}/{version}/{name}"
        compiler_files.append(download(url, downloads / name, checksum))
    return platform, runtime, compiler_files


def argfile(path, values):
    def quote(value):
        return '"' + str(value).replace("\\", "/").replace('"', '\\"') + '"'
    path.write_text("\n".join(quote(value) for value in values) + "\n", encoding="utf-8")


def compile_plugin(platform, runtime, compiler, test):
    name = "caro-kann-tests.jar" if test else "caro-kann.jar"
    output = CACHE / name
    arguments = CACHE / f"{name}.args"
    sources = sorted((ROOT / "src/main/kotlin").rglob("*.kt"))
    if test:
        sources += sorted((ROOT / "src/test/kotlin").rglob("*.kt"))
    classpath = os.pathsep.join(str(path.relative_to(ROOT)) for path in sorted((platform / "lib").glob("*.jar")))
    argfile(arguments, [
        "-cp", os.pathsep.join(str(path.relative_to(ROOT)) for path in compiler),
        "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect", "-jvm-target", "25",
        "-classpath", classpath, "-d", output.relative_to(ROOT), *(path.relative_to(ROOT) for path in sources),
    ])
    subprocess.run([runtime / "bin/java.exe", "@" + str(arguments.relative_to(ROOT))], cwd=ROOT, check=True)
    if test:
        classpath = f"{output.relative_to(ROOT)};{platform.relative_to(ROOT) / 'lib/*'}"
        subprocess.run([runtime / "bin/java.exe", "-cp", classpath, "caro.kann.ToolCommandsTestKt"], cwd=ROOT, check=True)
        return output
    with zipfile.ZipFile(output, "a", compression=zipfile.ZIP_DEFLATED) as module:
        resources = ROOT / "src/main/resources"
        for path in sorted(resources.rglob("*")):
            if path.is_file():
                module.write(path, path.relative_to(resources).as_posix())
    return output


def brand(platform, target):
    png = (ROOT / "caro_kann_logo_transparent.png").read_bytes()
    splash_1x = (ROOT / "caro_kann_splash.png").read_bytes()
    splash_2x = (ROOT / "caro_kann_splash@2x.png").read_bytes()
    picture = base64.b64encode(png).decode("ascii")
    svg = (
        '<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" '
        'viewBox="0 0 128 128" width="128" height="128"><image width="128" height="128" '
        f'xlink:href="data:image/png;base64,{picture}"/></svg>'
    ).encode()
    app_info_path = "idea/IdeaApplicationInfo.xml"
    customization = "lib/intellij.idea.community.customization.jar"
    namespace = "http://jetbrains.org/intellij/schema/application-info"
    ET.register_namespace("", namespace)
    with zipfile.ZipFile(platform / customization) as source:
        info = ET.fromstring(source.read(app_info_path))
        names = info.find(f"{{{namespace}}}names")
        names.attrib.update(product="Caro-Kann", fullname="Caro-Kann", script="caro-kann", motto="Rust and Zet IDE")
        company = info.find(f"{{{namespace}}}company")
        company.attrib.update(name="Caro-Kann", copyrightStart="2026")
        company.attrib.pop("url", None)
        build = info.find(f"{{{namespace}}}build")
        build.set("number", "IC-" + PLATFORM)
        build.set("date", "20260722")
        major, minor, patch = VERSION.split(".")
        info.find(f"{{{namespace}}}version").attrib.update(major=major, minor=f"{minor}.{patch}")
        with zipfile.ZipFile(target / customization, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=1) as branded:
            for entry in source.infolist():
                data = source.read(entry)
                if entry.filename == app_info_path:
                    data = ET.tostring(info, encoding="utf-8")
                elif entry.filename.startswith("idea-ce") and entry.filename.endswith(".svg"):
                    data = svg
                elif entry.filename in ("idea_community_logo.png", "idea_community_logo_kotlin_15.png"):
                    data = splash_1x
                elif entry.filename in ("idea_community_logo@2x.png", "idea_community_logo_kotlin_15@2x.png"):
                    data = splash_2x
                branded.writestr(entry.filename, data)
    (target / "bin/caro-kann.svg").write_bytes(svg)


def assemble(platform, runtime, plugin, target=CACHE / "Caro-Kann"):
    print("Assembling Caro-Kann", flush=True)
    target.mkdir(exist_ok=True)
    shutil.copytree(platform, target, dirs_exist_ok=True)
    shutil.copytree(runtime, target / "jbr", dirs_exist_ok=True)
    brand(platform, target)
    plugin_lib = target / "plugins/caro-kann/lib"
    plugin_lib.mkdir(parents=True, exist_ok=True)
    shutil.copy2(plugin, plugin_lib)

    product = json.loads((platform / "product-info.json").read_text(encoding="utf-8"))
    launch = next(item for item in product["launch"] if item["os"] == "Windows" and item["arch"] == "amd64")
    product.update({
        "name": "Caro-Kann", "version": VERSION, "envVarBaseName": "CARO_KANN",
        "dataDirectoryName": "CaroKann2026.2", "svgIconPath": "bin/caro-kann.svg",
        "productVendor": "Caro-Kann", "launch": [launch],
    })
    launch.update(launcherPath="Caro-Kann.exe", javaExecutablePath="jbr/bin/java.exe")
    (target / "product-info.json").write_text(json.dumps(product, indent=2), encoding="utf-8")
    shutil.copy2(platform / "bin/win/idea.properties", target / "bin/idea.properties")
    shutil.copy2(ROOT / "caro_kann.ico", target / "bin/caro-kann.ico")
    for path in (platform / "bin/win/amd64").iterdir():
        if path.is_file() and path.suffix.lower() in (".exe", ".dll") and path.name != "launcher.exe":
            shutil.copy2(path, target / "bin")

    vm_options = (platform / launch["vmOptionsFilePath"]).read_text().splitlines()
    vm_options = [line.replace('=""', '=') for line in vm_options if line.startswith("-")]
    upstream_launch = (platform / "bin/idea.bat").read_text()
    opens = re.findall(r"--add-opens=[\w./-]+=ALL-UNNAMED", upstream_launch)
    classpath = ";".join(f"lib/{name}" for name in launch["bootClassPathJarNames"])
    argfile(target / "bin/caro-kann.args", [
        *vm_options, *dict.fromkeys(opens), "--enable-native-access=ALL-UNNAMED",
        "-Xbootclasspath/a:lib/nio-fs.jar", "-Djava.system.class.loader=com.intellij.util.lang.PathClassLoader",
        "-Didea.paths.selector=CaroKann2026.2", "-Didea.vendor.name=Caro-Kann", "-Didea.platform.prefix=Idea",
        "-Dintellij.platform.load.app.info.from.resources=true",
        "-Didea.disable.collect.statistics=true", "-Didea.suppress.statistics.report=true",
        "-Djb.consents.confirmation.enabled=false",
        "-Dide.check.windows.defender.rules=false",
        "-Dide.show.plugin.suggestions.on.open=false",
        "-Didea.no.jre.check=true", "-Dsplash=true", "-Didea.plugins.compatible.build=IC-" + PLATFORM,
        "-Djna.boot.library.path=lib/jna/amd64", "-Djna.nosys=true", "-Djna.noclasspath=true",
        "-Dpty4j.preferred.native.folder=lib/pty4j", "-Dskiko.library.path=lib/skiko-awt-runtime-all",
        "-Dintellij.platform.runtime.repository.path=modules/module-descriptors.dat",
        "-Dcompose.swing.render.on.graphics=true", "-Dio.netty.allocator.type=pooled",
        "-Daether.connector.resumeDownloads=false", "-cp", classpath, "com.intellij.idea.Main",
    ])

    csc = Path(os.environ["WINDIR"]) / "Microsoft.NET/Framework64/v4.0.30319/csc.exe"
    subprocess.run([csc, "/nologo", "/target:winexe", "/platform:x64", "/optimize+",
                    f"/win32icon:{ROOT / 'caro_kann.ico'}", f"/out:{target / 'Caro-Kann.exe'}",
                    ROOT / "launcher/Launcher.cs"], check=True)
    return target


def package(target):
    directory = ROOT / "dist"
    directory.mkdir(exist_ok=True)
    archive = directory / f"Caro-Kann-{VERSION}-windows-x64.zip"
    partial = archive.with_suffix(".partial")
    print(f"Writing {archive.name}", flush=True)
    with zipfile.ZipFile(partial, "w", allowZip64=True) as bundle:
        for path in sorted(target.rglob("*")):
            if path.is_file():
                relative = path.relative_to(target)
                if relative.parts[:2] in (("jbr", "jmods"), ("jbr", "include")):
                    continue
                bundle.write(path, (Path("Caro-Kann") / relative).as_posix(), compress_type=zipfile.ZIP_DEFLATED, compresslevel=3)
    partial.replace(archive)
    print(archive)


def inno_compiler():
    version, checksum = INNO
    tools = CACHE / "setup-tools"
    home = tools / f"inno-{version}"
    if not (home / "ISCC.exe").exists():
        url = f"https://github.com/jrsoftware/issrc/releases/download/is-{version.replace('.', '_')}/innosetup-{version}.exe"
        setup = download(url, tools / f"innosetup-{version}.exe", checksum)
        print("Extracting Inno Setup", flush=True)
        # Portable mode unpacks the compiler without registry entries or an uninstaller.
        subprocess.run([setup, "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/CURRENTUSER", "/PORTABLE=1", f"/DIR={home}"], check=True)
    return home / "ISCC.exe"


def installer(target):
    directory = ROOT / "dist"
    directory.mkdir(exist_ok=True)
    print("Compiling setup wizard", flush=True)
    setup = directory / f"Caro-Kann-{VERSION}-setup-windows-x64.exe"
    with tempfile.TemporaryDirectory(prefix="setup-output-", dir=CACHE) as staging:
        subprocess.run([inno_compiler(), "/Q", f"/DAppVersion={VERSION}", f"/DAppSource={target}", f"/DOutputDir={staging}",
                        ROOT / "installer/Caro-Kann.iss"], check=True)
        (Path(staging) / setup.name).replace(setup)
    print(setup)
    return setup


def bootstrap():
    directory = ROOT / "dist"
    directory.mkdir(exist_ok=True)
    CACHE.mkdir(exist_ok=True)
    output = directory / "Caro-Kann-Setup.exe"
    csc = Path(os.environ["WINDIR"]) / "Microsoft.NET/Framework64/v4.0.30319/csc.exe"
    with tempfile.TemporaryDirectory(prefix="bootstrap-output-", dir=CACHE) as staging:
        temporary = Path(staging) / output.name
        subprocess.run([
            csc, "/nologo", "/target:winexe", "/platform:x64", "/optimize+", "/codepage:65001",
            f"/out:{temporary}", f"/win32icon:{ROOT / 'caro_kann.ico'}",
            f"/win32manifest:{ROOT / 'installer/OnlineSetup.manifest'}",
            "/reference:System.Net.Http.dll", "/reference:System.Runtime.Serialization.dll",
            ROOT / "installer/OnlineSetup.cs", ROOT / "installer/GitHubRelease.cs",
        ], check=True)
        temporary.replace(output)
    print(output)


def checksums():
    directory = ROOT / "dist"
    lines = []
    paths = list(directory.glob(f"Caro-Kann-{VERSION}-*"))
    paths.extend(directory.glob("Caro-Kann-Setup.exe"))
    for path in sorted(paths):
        if path.suffix in (".zip", ".exe"):
            with path.open("rb") as data:
                lines.append(f"{hashlib.file_digest(data, 'sha256').hexdigest()} *{path.name}\n")
    partial = directory / "SHA256SUMS.partial"
    partial.write_text("".join(lines), encoding="ascii")
    partial.replace(directory / "SHA256SUMS.txt")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--test", action="store_true", help="compile and run the tool adapter tests")
    mode.add_argument("--app-only", action="store_true", help="assemble the unpacked application without making a ZIP or setup")
    mode.add_argument("--setup-only", action="store_true", help="assemble the application and build only the offline installer")
    mode.add_argument("--bootstrap-only", action="store_true", help="build only the unversioned online setup wizard")
    args = parser.parse_args()
    if os.name != "nt":
        parser.error("This build produces the Windows x64 application and must run on Windows.")
    if args.bootstrap_only:
        bootstrap()
        checksums()
        return
    platform, runtime, compiler = prepare()
    plugin = compile_plugin(platform, runtime, compiler, args.test)
    if not args.test:
        target = assemble(platform, runtime, plugin)
        if not args.app_only:
            if not args.setup_only:
                package(target)
                bootstrap()
            installer(target)
            checksums()
        print(target / "Caro-Kann.exe")


if __name__ == "__main__":
    main()
