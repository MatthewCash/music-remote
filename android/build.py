#!/usr/bin/env python3
"""Credential-free, pinned-source Morphe build with project-local SDK/cache/temp storage."""
from pathlib import Path
import json
import os
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parent.parent
vendor = ROOT / "vendor"
build = ROOT / "build"
vendor.mkdir(exist_ok=True)
(build / "tmp").mkdir(parents=True, exist_ok=True)

def run(*command, cwd=ROOT, **kwargs):
    subprocess.run(command, cwd=cwd, check=True, **kwargs)

pins = json.loads((ROOT / "android/build-dependencies.json").read_text())
for name, commit in pins.items():
    destination = vendor / name
    if not (destination / ".git").exists():
        run("git", "clone", "--no-checkout", "--filter=blob:none", f"https://github.com/MorpheApp/{name}.git", str(destination))
        run("git", "fetch", "--depth", "1", "origin", commit, cwd=destination)
        run("git", "checkout", "--detach", commit, cwd=destination)
    current = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=destination, text=True).strip()
    if current != commit:
        sys.exit(f"Refusing to change existing {name} checkout: expected {commit}, found {current}")

patches = Path(os.environ.get("MUSIC_REMOTE_BUILD_DIR", str(vendor / "morphe-tablet"))).resolve()
if not (patches / ".desktop-remote-overlay").exists():
    run(sys.executable, "android/install.py", str(patches))
else:
    pin = json.loads((ROOT / "android/upstream.json").read_text())["commit"]
    actual = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=patches, text=True).strip()
    if actual != pin:
        sys.exit("Existing Morphe checkout does not match pinned upstream")
    for source in (ROOT / "android/overlay").iterdir():
        package = "patches/src/main/kotlin/app/morphe/patches/music/interaction/jam" if source.suffix == ".kt" else "extensions/music/src/main/java/app/morphe/extension/music/patches/jam"
        if (patches / package / source.name).read_bytes() != source.read_bytes():
            sys.exit(f"Installed overlay differs from source: {source.name}. Use a fresh checkout; existing work was not overwritten.")

def replace(path, before, after):
    text = path.read_text()
    if after in text:
        return
    if text.count(before) != 1:
        sys.exit(f"Build setup anchor mismatch: {path}")
    path.write_text(text.replace(before, after))

replace(patches / "settings.gradle.kts", "pluginManagement {", 'pluginManagement {\n    includeBuild("../morphe-patches-gradle-plugin")')
smali = '''
includeBuild("../smali") {
    dependencySubstitution {
        substitute(module("com.github.MorpheApp.smali:smali")).using(project(":smali"))
        substitute(module("com.github.MorpheApp.smali:smali-dexlib2")).using(project(":dexlib2"))
        substitute(module("com.github.MorpheApp.smali:smali-util")).using(project(":util"))
    }
}
'''
for path in [patches / "settings.gradle.kts", vendor / "morphe-patches-library/settings.gradle.kts"]:
    if 'includeBuild("../smali")' not in path.read_text():
        path.write_text(path.read_text() + smali)
# Preserve Java 17 bytecode compatibility; use the available JDK 21 compiler instead of downloading another JDK.
replace(patches / "patches/build.gradle.kts", "languageVersion.set(JavaLanguageVersion.of(17))", "languageVersion.set(JavaLanguageVersion.of(21))")
plugin = vendor / "morphe-patches-gradle-plugin/src/main/kotlin/app/morphe/patches/gradle/SettingsPlugin.kt"
replace(plugin, '            maven { repository ->\n                // A repository must be specified.', '            if (providers.gradleProperty("gpr.user").orElse(System.getenv("GITHUB_ACTOR") ?: "").get().isNotEmpty()) maven { repository ->\n                // A repository must be specified.')
replace(plugin, '.orElse(System.getenv("GITHUB_ACTOR")).get()', '.orElse(System.getenv("GITHUB_ACTOR") ?: "").get()')
replace(plugin, '.orElse(System.getenv("GITHUB_TOKEN")).get()', '.orElse(System.getenv("GITHUB_TOKEN") ?: "").get()')

run(sys.executable, "android/lyrics-session.py", str(patches))
run(sys.executable, "android/lyrics-recovery.py", str(patches))
run(sys.executable, "android/setup-sdk.py")
validation_source = ROOT / "android/validation/DesktopRemoteDeviceBuild.kt"
validation_target = patches / "patches/src/test/kotlin/app/morphe/patches/music/interaction/jam/DesktopRemoteDeviceBuild.kt"
if validation_target.exists() and validation_target.read_bytes() != validation_source.read_bytes():
    sys.exit(f"Refusing to overwrite changed validation source: {validation_target}")
shutil.copy2(validation_source, validation_target)
gradle = patches / "patches/build.gradle.kts"
if 'register<JavaExec>("validateDesktopRemote")' not in gradle.read_text():
    gradle.write_text(gradle.read_text() + '''
tasks.register<JavaExec>("validateDesktopRemote") {
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.morphe.patches.music.interaction.jam.DesktopRemoteDeviceBuildKt")
    maxHeapSize = "4g"
    systemProperty("java.io.tmpdir", System.getenv("TMPDIR") ?: System.getProperty("java.io.tmpdir"))
    providers.gradleProperty("remoteApk").orNull?.let { args(it) }
    providers.gradleProperty("remoteOutput").orNull?.let { args(it) }
    providers.gradleProperty("remoteFeatures").orNull?.let { args(it) }
}
''')
replace(gradle,
        '    providers.gradleProperty("remoteOutput").orNull?.let { args(it) }',
        '    providers.gradleProperty("remoteOutput").orNull?.let { args(it) }\n    providers.gradleProperty("remoteFeatures").orNull?.let { args(it) }')
env = dict(os.environ, ANDROID_HOME=str(build / "android-sdk"), ANDROID_SDK_ROOT=str(build / "android-sdk"),
           GRADLE_USER_HOME=str(build / "gradle-home"), TMPDIR=str(build / "tmp"))
tasks = sys.argv[1:] or [":patches:buildAndroid"]
run(str(patches / "gradlew"), *tasks, f"-Djava.io.tmpdir={build / 'tmp'}", "--console=plain", cwd=patches, env=env)
if ":patches:buildAndroid" in tasks:
    artifacts = list((patches / "patches/build/libs").glob("*.mpp"))
    if len(artifacts) != 1:
        sys.exit(f"Expected one patch bundle, found {artifacts}")
    artifact = build / "music-remote.mpp"
    shutil.copy2(artifacts[0], artifact)
    print(f"\nBuilt patch bundle: {artifact}")
