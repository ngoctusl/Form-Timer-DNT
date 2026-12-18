#!/usr/bin/env python3
import re
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "android"
APP_SRC = ANDROID / "app" / "src" / "main"
KOTLIN_DIR = APP_SRC / "kotlin" / "com" / "dnt" / "autoform"
NATIVE_TPL = ROOT / "native_android"


def main():
    KOTLIN_DIR.mkdir(parents=True, exist_ok=True)

    manifest_src = NATIVE_TPL / "AndroidManifest.xml"
    if manifest_src.exists():
        shutil.copy2(manifest_src, APP_SRC / "AndroidManifest.xml")

    res_src = NATIVE_TPL / "res"
    if res_src.exists():
        for mipmap_dir in res_src.glob("mipmap-*"):
            dst_dir = APP_SRC / "res" / mipmap_dir.name
            dst_dir.mkdir(parents=True, exist_ok=True)
            for png in mipmap_dir.glob("*.png"):
                shutil.copy2(png, dst_dir / png.name)
        xml_src = res_src / "xml"
        if xml_src.exists():
            xml_dst = APP_SRC / "res" / "xml"
            xml_dst.mkdir(parents=True, exist_ok=True)
            for xf in xml_src.glob("*.xml"):
                shutil.copy2(xf, xml_dst / xf.name)
        anydpi = APP_SRC / "res" / "mipmap-anydpi-v26"
        if anydpi.exists():
            shutil.rmtree(anydpi)

    for kt in (NATIVE_TPL / "kotlin").glob("*.kt"):
        shutil.copy2(kt, KOTLIN_DIR / kt.name)

    for old_kt in (APP_SRC / "kotlin").rglob("MainActivity.kt"):
        if old_kt.resolve() != (KOTLIN_DIR / "MainActivity.kt").resolve():
            old_kt.unlink()

    for gradle_name in ["build.gradle.kts", "build.gradle"]:
        top_gradle = ANDROID / gradle_name
        if top_gradle.exists():
            txt = top_gradle.read_text(encoding="utf-8")
            mirror = (
                'maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }'
                if gradle_name.endswith(".kts")
                else 'maven { url "https://maven-central.storage-download.googleapis.com/maven2/" }'
            )
            if "maven-central.storage-download.googleapis.com" not in txt and "mavenCentral()" in txt:
                txt = txt.replace("mavenCentral()", f"{mirror}\n        mavenCentral()")
                top_gradle.write_text(txt, encoding="utf-8")

    ks_src = NATIVE_TPL / "keystore" / "form_timer_dnt_release.jks"
    ks_dst = ANDROID / "app" / "form_timer_dnt_release.jks"
    has_ks = False
    if ks_src.exists():
        shutil.copy2(ks_src, ks_dst)
        has_ks = True

    for gradle_name in ["build.gradle.kts", "build.gradle"]:
        app_gradle = ANDROID / "app" / gradle_name
        if app_gradle.exists():
            txt = app_gradle.read_text(encoding="utf-8")
            txt = re.sub(r'namespace\s*=?\s*["\'][^"\']+["\']', 'namespace = "com.dnt.autoform"', txt)
            txt = re.sub(r'applicationId\s*=?\s*["\'][^"\']+["\']', 'applicationId = "com.dnt.autoform"', txt)
            txt = txt.replace("flutter.minSdkVersion", "24")

            if has_ks and "form_timer_dnt_release.jks" not in txt:
                if gradle_name.endswith(".kts"):
                    signing_block = (
                        '    signingConfigs {\n'
                        '        create("release") {\n'
                        '            storeFile = file("form_timer_dnt_release.jks")\n'
                        '            storePassword = "DntFormTimer#2026"\n'
                        '            keyAlias = "form_timer_dnt"\n'
                        '            keyPassword = "DntFormTimer#2026"\n'
                        '        }\n'
                        '    }\n'
                        '    buildTypes {'
                    )
                    if "buildTypes {" in txt:
                        txt = txt.replace("buildTypes {", signing_block, 1)
                    txt = txt.replace('signingConfigs.getByName("debug")', 'signingConfigs.getByName("release")')
                else:
                    signing_block = (
                        '    signingConfigs {\n'
                        '        release {\n'
                        '            storeFile file("form_timer_dnt_release.jks")\n'
                        '            storePassword "DntFormTimer#2026"\n'
                        '            keyAlias "form_timer_dnt"\n'
                        '            keyPassword "DntFormTimer#2026"\n'
                        '        }\n'
                        '    }\n'
                        '    buildTypes {'
                    )
                    if "buildTypes {" in txt:
                        txt = txt.replace("buildTypes {", signing_block, 1)
                    txt = txt.replace("signingConfigs.debug", "signingConfigs.release")

            app_gradle.write_text(txt, encoding="utf-8")

    widget_test = ROOT / "test" / "widget_test.dart"
    if widget_test.exists() and "MyApp" in widget_test.read_text(encoding="utf-8"):
        widget_test.write_text(
            "import 'package:flutter_test/flutter_test.dart';\n"
            "import 'package:autoform_dnt/app_version.dart';\n\n"
            "void main() {\n"
            "  test('AppVersion is defined', () {\n"
            "    expect(AppVersion.version.isNotEmpty, isTrue);\n"
            "  });\n"
            "}\n",
            encoding="utf-8",
        )

    print("Native Android configs applied successfully.")


if __name__ == "__main__":
    main()
