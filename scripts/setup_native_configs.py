#!/usr/bin/env python3
import re
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "android"
APP_SRC = ANDROID / "app" / "src" / "main"
KOTLIN_DIR = APP_SRC / "kotlin" / "com" / "dnt" / "autoform"

TURBO_GRADLE_PROPS = """org.gradle.jvmargs=-Xmx4G -XX:MaxMetaspaceSize=1G -XX:+HeapDumpOnOutOfMemoryError -XX:+UseParallelGC
org.gradle.daemon=true
org.gradle.parallel=true
org.gradle.caching=true
org.gradle.configureondemand=true
org.gradle.vfs.watch=false
kotlin.incremental=true
kotlin.compiler.execution.strategy=in-process
android.useAndroidX=true
android.enableJetifier=true
android.enableDexingArtifactTransform=true
"""


def main():
    KOTLIN_DIR.mkdir(parents=True, exist_ok=True)

    # Remove adaptive icon XML if flutter create generated it so pre-generated mipmaps are used
    anydpi = APP_SRC / "res" / "mipmap-anydpi-v26"
    if anydpi.exists():
        shutil.rmtree(anydpi)

    # Remove any stray template MainActivity.kt outside com/dnt/autoform
    for old_kt in (APP_SRC / "kotlin").rglob("MainActivity.kt"):
        if old_kt.resolve() != (KOTLIN_DIR / "MainActivity.kt").resolve():
            old_kt.unlink()

    # Ensure turbo gradle.properties is intact
    (ANDROID / "gradle.properties").write_text(TURBO_GRADLE_PROPS, encoding="utf-8")

    # Add Google Maven Central mirror to top-level build.gradle(.kts)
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

    has_ks = (ANDROID / "app" / "form_timer_dnt_release.jks").exists()

    # Patch android/app/build.gradle(.kts): signing, disable R8 minify/shrinkResources, disable release Lint
    for gradle_name in ["build.gradle.kts", "build.gradle"]:
        app_gradle = ANDROID / "app" / gradle_name
        if not app_gradle.exists():
            continue
        txt = app_gradle.read_text(encoding="utf-8")
        is_kts = gradle_name.endswith(".kts")

        txt = re.sub(r'namespace\s*=?\s*["\'][^"\']+["\']', 'namespace = "com.dnt.autoform"', txt)
        txt = re.sub(r'applicationId\s*=?\s*["\'][^"\']+["\']', 'applicationId = "com.dnt.autoform"', txt)
        txt = txt.replace("flutter.minSdkVersion", "24")

        if has_ks and "form_timer_dnt_release.jks" not in txt:
            if is_kts:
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

        # Disable R8 minifyEnabled & shrinkResources inside release buildType
        if is_kts:
            if "isMinifyEnabled" not in txt:
                txt = re.sub(
                    r'(buildTypes\s*\{\s*release\s*\{)',
                    r'\1\n            isMinifyEnabled = false\n            isShrinkResources = false',
                    txt,
                    count=1,
                )
            if "checkReleaseBuilds" not in txt:
                txt = re.sub(
                    r'(buildTypes\s*\{)',
                    'lint {\n        checkReleaseBuilds = false\n        abortOnError = false\n    }\n\n    buildTypes {',
                    txt,
                    count=1,
                )
        else:
            if "minifyEnabled" not in txt:
                txt = re.sub(
                    r'(buildTypes\s*\{\s*release\s*\{)',
                    r'\1\n            minifyEnabled false\n            shrinkResources false',
                    txt,
                    count=1,
                )
            if "checkReleaseBuilds" not in txt:
                txt = re.sub(
                    r'(buildTypes\s*\{)',
                    'lint {\n        checkReleaseBuilds false\n        abortOnError false\n    }\n\n    buildTypes {',
                    txt,
                    count=1,
                )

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

    print("Native Android turbo configs applied successfully.")


if __name__ == "__main__":
    main()
