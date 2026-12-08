"""Run a Caro-Kann installer smoke test on a clean Windows user account.

Test the clean install, isolated launcher, repair, and uninstall lifecycle with:

    python installer/qa_smoke.py dist/Caro-Kann-0.1.1-setup-windows-x64.exe \
        --portable dist/Caro-Kann-0.1.1-windows-x64.zip --desktop-task desktopicon \
        --expect-nonempty-rejection --expect-junction-rejection

Use a single command line in PowerShell. Reports stay in the local .build directory.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tempfile
import time
import winreg
import zipfile


UNINSTALL_ROOT = r"Software\Microsoft\Windows\CurrentVersion\Uninstall"
DISPLAY_NAME = "Caro-Kann"
SETUP_FILENAME = re.compile(
    r"Caro-Kann-(?P<version>(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*))-setup-windows-x64\.exe"
)


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


def uninstall_entries(hive):
    found = {}
    for view in (winreg.KEY_WOW64_64KEY, winreg.KEY_WOW64_32KEY):
        try:
            root = winreg.OpenKey(hive, UNINSTALL_ROOT, 0, winreg.KEY_READ | view)
        except FileNotFoundError:
            continue
        with root:
            for index in range(winreg.QueryInfoKey(root)[0]):
                name = winreg.EnumKey(root, index)
                try:
                    with winreg.OpenKey(root, name) as current:
                        values = {item[0]: item[1] for item in (winreg.EnumValue(current, i) for i in range(winreg.QueryInfoKey(current)[1]))}
                except FileNotFoundError:
                    continue
                if str(values.get("DisplayName", "")).casefold().startswith(DISPLAY_NAME.casefold()):
                    found[name] = values
    return found


def winpath_equal(left, right):
    return os.path.normcase(os.path.normpath(str(left))) == os.path.normcase(os.path.normpath(str(right)))


def wait_until(predicate, timeout=50):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if result := predicate():
            return result
        time.sleep(0.3)
    return None


def log(message):
    print(message, flush=True)


def hash_file(path):
    with path.open("rb") as data:
        return hashlib.file_digest(data, "sha256").hexdigest()


def expected_version(installer):
    match = SETUP_FILENAME.fullmatch(installer.name)
    require(
        match is not None,
        f"Unexpected offline installer filename {installer.name!r}; expected Caro-Kann-X.Y.Z-setup-windows-x64.exe",
    )
    return match.group("version")


def assert_portable_equivalent(destination, package, report):
    """Prove the installer can supply every portable payload byte offline."""
    with zipfile.ZipFile(package) as archive:
        expected = {item.filename.removeprefix("Caro-Kann/"): item for item in archive.infolist() if not item.is_dir()}
        actual = {path.relative_to(destination).as_posix(): path for path in destination.rglob("*") if path.is_file()}
        extra = set(actual) - set(expected)
        extra = {path for path in extra if path != "Caro-Kann.installed" and not path.startswith("unins")}
        missing = set(expected) - set(actual)
        require(not extra and not missing, f"Installed payload has missing files {list(sorted(missing))[:10]} and extra files {list(sorted(extra))[:10]}")
        checked = {}
        for relative, item in expected.items():
            require(actual[relative].stat().st_size == item.file_size, f"Incorrect installed length: {relative}")
            with archive.open(item) as source:
                digest = hashlib.file_digest(source, "sha256").hexdigest()
            installed_sha = hash_file(actual[relative])
            require(installed_sha == digest, f"Incorrect installed SHA-256: {relative}")
            checked[relative] = installed_sha
        report.write_text(json.dumps(checked, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    log(f"PASS: all {len(expected)} installed payload files match the portable package by SHA-256")


def child(args, *, timeout=180):
    result = subprocess.run([str(arg) for arg in args], timeout=timeout)
    return result.returncode


def setup(setup_exe, target, report, *, desktop_task=None):
    args = [setup_exe, "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/NOCLOSEAPPLICATIONS", "/LANG=english",
            f"/DIR={target}", f"/LOG={report}"]
    # Passing a named task tests the optional Desktop shortcut, while the default case takes the installer defaults.
    if desktop_task:
        args.append(f"/TASKS={desktop_task}")
    return child(args)


def discover_shortcuts():
    ps = "$s=New-Object -ComObject WScript.Shell; $folders=@([Environment]::GetFolderPath('Programs'), [Environment]::GetFolderPath('DesktopDirectory')); $r=@(Get-ChildItem -LiteralPath $folders -Filter '*Caro-Kann*.lnk' -File -Recurse -ErrorAction SilentlyContinue | ForEach-Object { $l=$s.CreateShortcut($_.FullName); [pscustomobject]@{path=$_.FullName;target=$l.TargetPath;working=$l.WorkingDirectory} }); ConvertTo-Json -InputObject $r -Compress"
    result = subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", "$OutputEncoding=[Console]::OutputEncoding=[Text.UTF8Encoding]::new(); " + ps], check=True, capture_output=True, encoding="utf-8")
    return json.loads(result.stdout)


def assert_registered(destination, version):
    local = uninstall_entries(winreg.HKEY_CURRENT_USER)
    machine = uninstall_entries(winreg.HKEY_LOCAL_MACHINE)
    require(len(local) == 1, f"Expected one per-user installed-app entry, got {list(local)}")
    require(not machine, f"Unexpected machine-wide installed-app entry: {list(machine)}")
    data = next(iter(local.values()))
    require(data.get("DisplayVersion") == version, f"Unexpected DisplayVersion: {data.get('DisplayVersion')} (expected {version})")
    require(winpath_equal(data.get("InstallLocation"), destination), f"InstallLocation differs: {data.get('InstallLocation')}")
    uninstaller = next(destination.glob("unins*.exe"), None)
    require(uninstaller is not None, "Uninstaller missing")
    require(str(uninstaller).casefold() in data.get("UninstallString", "").casefold(), "Registry uninstall command does not point to the installed uninstaller")
    return uninstaller


def launch_without_cargo(destination, profile, while_running):
    env = os.environ.copy()
    env["CARO_KANN_PROFILE"] = str(profile)
    env.pop("CARO_KANN_CONSOLE", None)
    windows = Path(os.environ["SystemRoot"])
    env["PATH"] = os.pathsep.join([str(windows / "System32"), str(windows)])
    require(shutil.which("cargo.exe", path=env["PATH"]) is None, "Cargo remains on the no-Cargo launch fixture PATH")
    with (profile.parent / "launcher.log").open("wb") as launcher_log:
        process = subprocess.Popen([str(destination / "Caro-Kann.exe")], cwd=destination, env=env, stdout=launcher_log, stderr=subprocess.STDOUT)
        executable = destination / "jbr/bin/javaw.exe"
        try:
            ide_log = profile / "log/idea.log"
            state = wait_until(lambda: ide_log.read_text(encoding="utf-8", errors="replace") if ide_log.is_file() and ide_log.stat().st_size else None)
            require(state, f"Did not see IDE logs, launcher exit status {process.poll()}")
            def startup_completed():
                contents = ide_log.read_text(encoding="utf-8", errors="replace")
                return any("Loaded bundled plugins:" in line and "Caro-Kann Workspace" in line for line in contents.splitlines())

            state = wait_until(startup_completed)
            require(state and process.poll() is None and executable.is_file(), "Installed application did not stay running with its bundled JBR")
            log("PASS: launcher initialized IDE on a Windows-only PATH with no Cargo/Java/Python lookup")
            while_running(process)
        finally:
            # Stop only the launched test process and its private child tree.
            if process.poll() is None:
                child([windows / "System32" / "taskkill.exe", "/PID", str(process.pid), "/T", "/F"], timeout=30)
                process.wait(timeout=30)


def uninstall(uninstaller, report):
    return child([uninstaller, "/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", f"/LOG={report}"])


def test_junction_refusal(destination, scratch, uninstaller, logs, version):
    external = scratch / "Kurulum dışı bağlantı hedefi"
    external.mkdir()
    protected_file = external / "kullanıcı-çalışması.txt"
    protected_data = b"uninstall must preserve data outside the installation\n"
    protected_file.write_bytes(protected_data)
    junction = destination / "installer-link-probe"
    create_junction = (
        "New-Item -ItemType Junction -Path $env:CARO_KANN_QA_LINK "
        "-Target $env:CARO_KANN_QA_LINK_TARGET -ErrorAction Stop | Out-Null"
    )
    env = {**os.environ, "CARO_KANN_QA_LINK": str(junction), "CARO_KANN_QA_LINK_TARGET": str(external)}
    subprocess.run(["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", create_junction], check=True, env=env)
    try:
        report = logs / "reject-junction-uninstall.log"
        result = uninstall(uninstaller, report)
        require(result != 0, "Uninstall was not blocked by the test junction")
        require("Remove the link from the installation path before uninstalling" in report.read_text(encoding="utf-8-sig", errors="replace"),
                f"Uninstall failed outside its junction guard, inspect {report}")
        require((destination / "Caro-Kann.exe").is_file(), "Blocked uninstall deleted the installed launcher")
        assert_registered(destination, version)
        require(protected_file.read_bytes() == protected_data, "Blocked uninstall altered junction target data")
    finally:
        if junction.is_dir():
            require(junction.lstat().st_reparse_tag == stat.IO_REPARSE_TAG_MOUNT_POINT, "Fixture entry changed; refusing to delete")
            junction.rmdir()
    require(protected_file.read_bytes() == protected_data, "Removing the fixture junction altered its target")
    log("PASS: uninstall refused a linked directory and preserved registration and external data")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("installer", type=Path)
    parser.add_argument("--portable", type=Path)
    parser.add_argument("--desktop-task")
    parser.add_argument("--expect-nonempty-rejection", action="store_true")
    parser.add_argument("--expect-junction-rejection", action="store_true")
    ns = parser.parse_args()
    installer = ns.installer.resolve(strict=True)
    version = expected_version(installer)
    report_root = Path(__file__).resolve().parents[1] / ".build"
    report_root.mkdir(exist_ok=True)
    scratch = Path(tempfile.mkdtemp(prefix="Caro-Kann QA Çalışma ", dir=report_root))
    destination = scratch / "Kurulum denemesi şğ"
    logs = scratch / "logs"
    logs.mkdir()
    sentinel = destination / "kullanıcı-çalışması.txt"
    managed_sentinels = [destination / name / "kullanıcı-çalışması.txt" for name in ("bin", "lib", "plugins")]
    project = scratch / "Zet projesi ü" / "örnek.zet"
    profile_marker = scratch / "Caro-Kann-test-profile" / "config" / "ayar-koru.txt"
    project.parent.mkdir()
    project.write_text("fn main() {}\n", encoding="utf-8")
    profile_marker.parent.mkdir(parents=True)
    profile_marker.write_text("settings marker\n", encoding="utf-8")
    own_work = b"unmanaged test data\n"
    log(f"Fixture: {scratch}")
    log(f"Installer SHA-256: {hash_file(installer)}")
    require(not uninstall_entries(winreg.HKEY_CURRENT_USER) and not uninstall_entries(winreg.HKEY_LOCAL_MACHINE), "A Caro-Kann installation already exists. Refusing to touch it.")
    baseline_links = discover_shortcuts()
    require(not baseline_links, "Pre-existing Caro-Kann links found. Refusing to replace them.")
    uninstaller = None
    try:
        if ns.expect_nonempty_rejection:
            conflict = scratch / "Başka projenin klasörü"
            conflict.mkdir()
            original = conflict / "mevcut-proje.txt"
            original.write_bytes(b"unrelated project content\n")
            result = setup(installer, conflict, logs / "reject.log")
            require(result != 0, "Unsafe non-empty destination was accepted")
            require(original.read_bytes() == b"unrelated project content\n" and list(conflict.iterdir()) == [original], "Rejected target was mutated")
            require(not uninstall_entries(winreg.HKEY_CURRENT_USER), "Rejected install created an uninstall entry")
            log("PASS: existing unrelated nonempty destination rejected without mutation")
            fake = scratch / "Sahte kurulum işareti"
            fake.mkdir()
            marker = fake / "Caro-Kann.installed"
            marker.write_bytes(b"unrelated directory, not a registered installation\n")
            result = setup(installer, fake, logs / "reject-marker.log")
            require(result != 0 and list(fake.iterdir()) == [marker], "Unregistered marker-only destination was accepted or mutated")
            log("PASS: unregistered marker-only directory rejected without mutation")
        result = setup(installer, destination, logs / "install.log")
        require(result == 0, f"Clean install failed with {result}; inspect {logs / 'install.log'}")
        uninstaller = assert_registered(destination, version)
        for path in ("Caro-Kann.exe", "jbr/bin/javaw.exe", "jbr/lib/modules", "bin/caro-kann.args", "product-info.json"):
            require((destination / path).is_file(), f"Payload missing: {path}")
        before = {part: hash_file(destination / part) for part in ("Caro-Kann.exe", "jbr/bin/javaw.exe", "product-info.json", "bin/caro-kann.args")}
        links = discover_shortcuts()
        target_exe = destination / "Caro-Kann.exe"
        app_links = [link for link in links if winpath_equal(link["target"], target_exe)]
        require(any("start menu" in link["path"].casefold() for link in app_links), f"Missing Start Menu shortcut: {links}")
        require(not any("desktop" in link["path"].casefold() for link in app_links), "Desktop shortcut was unexpectedly selected by default")
        log("PASS: clean install in Unicode/space path, payload, per-user registration, and default Start Menu shortcut only")
        if ns.portable:
            assert_portable_equivalent(destination, ns.portable, logs / "installed-payload-sha256.json")
        def while_running(launcher):
            result = setup(installer, destination, logs / "reject-running-reinstall.log", desktop_task=ns.desktop_task)
            require(result != 0 and launcher.poll() is None, f"Running IDE was stopped or running reinstall accepted: {result}, launcher {launcher.poll()}")
            require(before == {part: hash_file(destination / part) for part in before}, "Running reinstall changed a payload file")
            log("PASS: running IDE blocked a reinstall and stayed open")

        launch_without_cargo(destination, profile_marker.parent.parent, while_running)
        for marker in (sentinel, *managed_sentinels):
            marker.write_bytes(own_work)
        alternate = scratch / "Ayrı kurulum yolu"
        result = setup(installer, alternate, logs / "reject-different-path.log", desktop_task=ns.desktop_task)
        require(result != 0 and not alternate.exists(), "Setup allowed same product registration at a second path")
        assert_registered(destination, version)
        log("PASS: alternate destination rejected while original installation is registered")
        result = setup(installer, destination, logs / "reinstall.log", desktop_task=ns.desktop_task)
        require(result == 0, f"Reinstall failed with {result}")
        uninstaller = assert_registered(destination, version)
        require(before == {part: hash_file(destination / part) for part in before}, "Reinstall altered a validated payload file")
        require(all(marker.read_bytes() == own_work for marker in (sentinel, *managed_sentinels)), "Reinstall did not preserve unmanaged files")
        if ns.desktop_task:
            require(any("desktop" in link["path"].casefold() and winpath_equal(link["target"], target_exe) for link in discover_shortcuts()), "Optional Desktop shortcut missing after explicit selection")
        log("PASS: same-version reinstall preserved unmanaged data, payload, and single registration")
        if ns.expect_junction_rejection:
            test_junction_refusal(destination, scratch, uninstaller, logs, version)
        result = uninstall(uninstaller, logs / "uninstall.log")
        require(result == 0, f"Uninstall failed with {result}")
        require(wait_until(lambda: not uninstall_entries(winreg.HKEY_CURRENT_USER)), "Uninstall entry remains")
        require(wait_until(lambda: not uninstaller.is_file()), "Uninstaller still installed")
        require(not discover_shortcuts(), "Caro-Kann shortcuts remain after uninstall")
        require(not target_exe.is_file() and not (destination / "jbr/bin/javaw.exe").is_file(), "Installed executable/JBR remains")
        require(all(marker.read_bytes() == own_work for marker in (sentinel, *managed_sentinels)), "Uninstall removed unmanaged files within install root/subfolders")
        require(project.read_text(encoding="utf-8") == "fn main() {}\n" and profile_marker.read_text(encoding="utf-8") == "settings marker\n", "Uninstall altered project or profile")
        log("PASS: uninstall removed setup-owned launcher/JBR/shortcuts/registry and preserved all unmanaged files")
    finally:
        if uninstaller and uninstaller.is_file() and any(winpath_equal(entry.get("InstallLocation"), destination) for entry in uninstall_entries(winreg.HKEY_CURRENT_USER).values()):
            log("QA cleanup: invoking only the fixture's registered uninstaller")
            uninstall(uninstaller, logs / "cleanup-uninstall.log")


if __name__ == "__main__":
    main()
