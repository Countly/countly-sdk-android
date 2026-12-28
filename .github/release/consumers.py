"""Gradle commands for the clean app in .github/release/consumers that builds against a staged release."""

import os
import re

ANDROID_PROJECT = ".github/release/consumers/android"
FLAGS = ["--no-daemon", "--no-configuration-cache", "--stacktrace"]
AGP_CLASSPATH = re.compile(r"""com\.android\.tools\.build:gradle:([^'"\s]+)""")
ENV_GRADLE = re.compile(r"\{env:(?P<name>[A-Za-z0-9_]+)\}")


def project_agp(build_gradle):
    """The AGP version the checkout's root build.gradle builds with."""
    return AGP_CLASSPATH.search(build_gradle).group(1)


def gradle_executable(pair, gradlew, environ=None):
    """The Gradle one pair builds with: the checkout's wrapper for "{gradlew}", the executable an environment variable
    holds for "{env:NAME}" (the release workflow installs each Gradle version and records its path there), else the
    command as written. Raises ValueError when the named variable is not set."""
    environ = os.environ if environ is None else environ
    if pair["gradle"] == "{gradlew}":
        return gradlew
    match = ENV_GRADLE.fullmatch(pair["gradle"])
    if match is None:
        return pair["gradle"]
    path = environ.get(match.group("name"))
    if not path:
        raise ValueError(f"{pair['name']}: {match.group('name')} does not name a Gradle executable in this environment")
    return path


def pairs_for(pairs, min_compile_sdk):
    """The pairs an artifact is built with: those whose compileSdk reaches the artifact's floor. Jetpack Compose needs
    compileSdk 30, so an app below it can not use a Compose library at all and is not a consumer of one."""
    if min_compile_sdk is None:
        return list(pairs)
    return [pair for pair in pairs if int(pair["compileSdk"]) >= int(min_compile_sdk)]


def android_command(pair, gradlew, repository, artifact, version, checkout_agp, environ=None):
    """Builds the consumer app with one AGP/Gradle pair against one artifact version: libraries are depended on, the
    plugin is applied. A pair whose AGP is "{project}" uses the checkout's own AGP, which its Gradle wrapper supports.
    A pair whose compileSdk is lower than the artifact declares as its floor builds with that floor instead."""
    gradle = gradle_executable(pair, gradlew, environ)
    agp = checkout_agp if pair["agp"] == "{project}" else pair["agp"]
    compile_sdk = pair["compileSdk"]
    if artifact.consumer_min_compile_sdk and int(artifact.consumer_min_compile_sdk) > int(compile_sdk):
        compile_sdk = artifact.consumer_min_compile_sdk
    command = [
        gradle, "-p", ANDROID_PROJECT, *FLAGS, "assembleDebug",
        f"-PcountlyRepository={repository}", f"-PagpVersion={agp}",
        f"-PconsumerCompileSdk={compile_sdk}", f"-PconsumerBuildTools={pair['buildTools']}",
    ]
    if artifact.consumer_probe == "plugin":
        return command + [f"-PcountlyPluginVersion={version}", "-PcountlyProbe=none"]
    return command + [f"-PcountlyDependency={artifact.coordinates}:{version}", f"-PcountlyProbe={artifact.consumer_probe}"]
