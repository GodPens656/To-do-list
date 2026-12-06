"""Build the Android app with its local Flet extensions.

Build an APK for arm64-v8a with ``flet build apk``. To repair an existing
Flutter project without building, use ``--patch-only path/to/flutter``.
"""

import argparse
import os
from pathlib import Path
import re
import shutil
import sys
import tempfile
import time
import xml.etree.ElementTree as ET


ANDROID = "http://schemas.android.com/apk/res/android"
AUTHORITY = "${applicationId}.provider"
FILE_PROVIDER = "androidx.core.content.FileProvider"
PATHS_META_DATA = "android.support.FILE_PROVIDER_PATHS"
PROJECT_ROOT = Path(__file__).resolve().parent
NOTIFICATION_PLUGIN = "flet_local_notifications"
NOTIFICATION_RECEIVER = "com.dexterous.flutterlocalnotifications.ScheduledNotification"


def _android(name):
    return f"{{{ANDROID}}}{name}"


def _read_xml(path):
    # Keep tools:node/tools:replace attributes and comments in existing projects.
    for _, (prefix, uri) in ET.iterparse(path, events=["start-ns"]):
        ET.register_namespace(prefix, uri)
    return ET.parse(path, parser=ET.XMLParser(target=ET.TreeBuilder(insert_comments=True)))


def _write_if_changed(tree, path, before):
    if ET.tostring(tree.getroot()) != before:
        ET.indent(tree, space="    ")
        path.parent.mkdir(parents=True, exist_ok=True)
        tree.write(path, encoding="utf-8", xml_declaration=True)


def configure_clipboard_provider(flutter_project):
    """Repair missing provider metadata without replacing other Android settings."""
    main = Path(flutter_project) / "android" / "app" / "src" / "main"
    manifest = main / "AndroidManifest.xml"
    if not manifest.is_file():
        raise ValueError(f"Не найден AndroidManifest.xml: {manifest}")
    ET.register_namespace("android", ANDROID)
    tree = _read_xml(manifest)
    before = ET.tostring(tree.getroot())
    application = tree.getroot().find("application")
    if application is None:
        raise ValueError(f"В {manifest} отсутствует <application>.")

    providers = application.findall("provider")
    provider = next((p for p in providers if AUTHORITY in
                     p.get(_android("authorities"), "").split(";")), None)
    if provider is None:
        # The manifest merger identifies providers by class name. Reuse an
        # existing FileProvider instead of creating a conflicting declaration.
        provider = next((p for p in providers if p.get(_android("name")) == FILE_PROVIDER), None)
        if provider is None:
            provider = ET.SubElement(application, "provider", {_android("name"): FILE_PROVIDER})
        authorities = provider.get(_android("authorities"), "")
        provider.set(_android("authorities"), f"{authorities};{AUTHORITY}" if authorities else AUTHORITY)
    provider.set(_android("exported"), "false")
    provider.set(_android("grantUriPermissions"), "true")
    metadata = next((m for m in provider.findall("meta-data")
                     if m.get(_android("name")) == PATHS_META_DATA), None)
    if metadata is None:
        metadata = ET.SubElement(provider, "meta-data", {_android("name"): PATHS_META_DATA})
    resource = metadata.get(_android("resource"), "@xml/provider_paths")
    if not re.fullmatch(r"@xml/[a-z][a-z0-9_]*", resource):
        raise ValueError(f"Неизвестный ресурс путей FileProvider: {resource}")
    metadata.set(_android("resource"), resource)
    metadata.attrib.pop(_android("value"), None)

    paths_file = main / "res" / "xml" / f"{resource.removeprefix('@xml/')}.xml"
    paths_tree = _read_xml(paths_file) if paths_file.exists() else ET.ElementTree(ET.Element("paths"))
    paths = paths_tree.getroot()
    if paths.tag != "paths":
        raise ValueError(f"В {paths_file} ожидался корневой элемент <paths>.")
    paths_before = ET.tostring(paths) if paths_file.exists() else None
    # Pasteboard.writeImage creates UUID.png directly in Context.cacheDir.
    # Only that private cache directory is needed; no storage permission.
    if not any(p.get("path") in (".", "./", "") for p in paths.findall("cache-path")):
        names = {p.get("name") for p in paths}
        name = "clipboard_images"
        while name in names:
            name += "_cache"
        ET.SubElement(paths, "cache-path", {"name": name, "path": "."})
    _write_if_changed(paths_tree, paths_file, paths_before)
    _write_if_changed(tree, manifest, before)
    return manifest


def configure_notification_delivery(manifest):
    tree = _read_xml(manifest)
    before = ET.tostring(tree.getroot())
    application = tree.getroot().find("application")
    for name in (NOTIFICATION_RECEIVER + "Receiver", NOTIFICATION_RECEIVER + "BootReceiver"):
        receiver = next((item for item in application.findall("receiver")
                         if item.get(_android("name")) == name), None)
        if receiver is None:
            receiver = ET.SubElement(application, "receiver", {
                _android("name"): name, _android("exported"): "false",
            })
        if name.endswith("BootReceiver") and receiver.find("intent-filter") is None:
            intent_filter = ET.SubElement(receiver, "intent-filter")
            for action in (
                "android.intent.action.BOOT_COMPLETED",
                "android.intent.action.MY_PACKAGE_REPLACED",
                "android.intent.action.QUICKBOOT_POWERON",
                "com.htc.intent.action.QUICKBOOT_POWERON",
            ):
                ET.SubElement(intent_filter, "action", {_android("name"): action})
    _write_if_changed(tree, manifest, before)

    gradle = manifest.parents[2] / "build.gradle.kts"
    original = gradle.read_text(encoding="utf-8")
    updated = original
    if "isCoreLibraryDesugaringEnabled" not in updated:
        updated, count = re.subn(r"(?m)^([ \t]*)compileOptions \{[ \t]*$",
                                 r"\g<0>\n\1    isCoreLibraryDesugaringEnabled = true", updated, count=1)
        if not count:
            raise ValueError(f"Не найден блок compileOptions в {gradle}")
    if 'coreLibraryDesugaring(' not in updated:
        updated += '\ndependencies {\n    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")\n}\n'
    if updated != original:
        gradle.write_text(updated, encoding="utf-8")


def stage_android_project(destination, module_name):
    app = destination / "app"
    app.mkdir()
    shutil.copy2(PROJECT_ROOT / "android/pyproject.toml", destination / "pyproject.toml")
    shutil.copy2(PROJECT_ROOT / f"{Path(module_name or 'main').stem}.py", app)
    if (PROJECT_ROOT / "secret.py").is_file():
        shutil.copy2(PROJECT_ROOT / "secret.py", app)
    ignore = shutil.ignore_patterns("__pycache__", "*.pyc")
    for name in ("Backend", "Frontend", "assets"):
        shutil.copytree(PROJECT_ROOT / name, app / name, ignore=ignore)
    shutil.copytree(PROJECT_ROOT / "src" / NOTIFICATION_PLUGIN, app / NOTIFICATION_PLUGIN, ignore=ignore)
    shutil.copy2(app / "assets/dnevnik.png", app / "assets/icon.png")


def main(argv=None):
    argv = list(sys.argv[1:] if argv is None else argv)
    parser = argparse.ArgumentParser(description=__doc__, add_help=False)
    parser.add_argument("--patch-only", type=Path, metavar="FLUTTER_PROJECT")
    options, build_args = parser.parse_known_args(argv)
    if options.patch_only is not None:
        if build_args:
            parser.error("--patch-only не принимает параметры сборки")
        print(f"FileProvider настроен: {configure_clipboard_provider(options.patch_only)}")
        return

    try:
        from flet_cli.commands.build import Command
    except ImportError as error:
        parser.error(f"Не найден Flet CLI: {error}. Установите flet-cli==0.82.0.")

    class AndroidBuildCommand(Command):
        def register_flutter_extensions(self):
            if output is not None:
                plugin = PROJECT_ROOT / "src/flutter" / NOTIFICATION_PLUGIN
                shutil.copytree(plugin, self.flutter_packages_temp_dir / NOTIFICATION_PLUGIN,
                                ignore=shutil.ignore_patterns(".dart_tool", "build", "test"))
            super().register_flutter_extensions()

        def run_flutter(self):
            manifest = configure_clipboard_provider(self.flutter_dir)
            if output is not None:
                configure_notification_delivery(manifest)
            properties = self.flutter_dir / "android/gradle.properties"
            with properties.open("a", encoding="utf-8") as file:
                # Use the ABI filter generated by Flet from target_arch.
                file.write("\ndisable-abi-filtering=true\n")
                # A persistent Gradle daemon can keep generated JARs locked on Windows.
                if output is not None and os.name == "nt":
                    file.write("org.gradle.daemon=false\n")
            super().run_flutter()

        def add_flutter_command_args(self, args):
            super().add_flutter_command_args(args)
            args.append("--target-platform=android-arm64")

        def copy_build_output(self):
            super().copy_build_output()
            if output is not None:
                output.mkdir(parents=True, exist_ok=True)
                for artifact in self.out_dir.iterdir():
                    if artifact.is_file():
                        shutil.copy2(artifact, output)
                self.rel_out_dir = str(output)

    build_parser = argparse.ArgumentParser(description=__doc__)
    command = AndroidBuildCommand(build_parser)
    parsed = build_parser.parse_args(["apk", *build_args])
    parsed.target_arch = ["arm64-v8a"]
    output = None
    if Path(parsed.python_app_path).resolve() != PROJECT_ROOT or parsed.show_platform_matrix:
        command.handle(parsed)
        return

    from Backend.version import APP_VERSION

    output = Path(parsed.output_dir or PROJECT_ROOT / "build/apk").resolve()
    parsed.output_dir = None  # Flet may replace its own temporary output directory.
    parsed.build_version = parsed.build_version or APP_VERSION
    if parsed.android_signing_key_store:
        parsed.android_signing_key_store = str(Path(parsed.android_signing_key_store).resolve())
    temp_root = Path(tempfile.gettempdir()).resolve()
    if os.name == "nt" and not str(temp_root).isascii():
        parser.error("Сборке Flutter нужен временный каталог с ASCII-путём. Укажите такой путь в TEMP.")
    windows = os.name == "nt"
    temporary = tempfile.TemporaryDirectory(
        prefix="todo-android-", dir=temp_root, ignore_cleanup_errors=windows,
    )
    working = Path(temporary.name)
    try:
        stage_android_project(working, parsed.module_name)
        parsed.python_app_path = str(working)
        command.handle(parsed)
    finally:
        temporary.cleanup()
        if windows and working.exists():
            # Windows can keep generated files open briefly after Gradle exits.
            time.sleep(1)
            temporary.cleanup()
            if working.exists():
                print(f"Не удалось полностью удалить временный каталог сборки {working}",
                      file=sys.stderr)


if __name__ == "__main__":
    main()
