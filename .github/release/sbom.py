"""Turns the CycloneDX plugin's per-project SBOM into the published component list of one artifact."""

import hashlib
import json
import subprocess
from pathlib import Path
from urllib.parse import quote

from layout import write_checksums


PROJECT_MARK = "?project_path="


def package_url(group, name, version, kind, public_base_url):
    """Package URL of a published Countly library, naming the Countly repository."""
    repository = quote(public_base_url.rstrip("/"), safe="")
    return f"pkg:maven/{group}/{name}@{version}?repository_url={repository}&type={kind}"


def purl(artifact, version, public_base_url):
    """Package URL of a published Countly artifact."""
    return package_url(artifact.group, artifact.artifact, version, "aar" if artifact.packaging == "aar" else "jar", public_base_url)


def normalize(bom, artifact, version, timestamp, public_base_url):
    """Sets the published coordinates, the licence and a fixed timestamp, and drops the random serial number."""
    metadata = bom.setdefault("metadata", {})
    old_ref = metadata.get("component", {}).get("bom-ref")
    ref = purl(artifact, version, public_base_url)
    metadata["component"] = {"type": "library", "bom-ref": ref, "group": artifact.group, "name": artifact.artifact, "version": version, "purl": ref, "licenses": [{"license": {"id": "MIT"}}]}
    metadata["timestamp"] = timestamp
    bom.pop("serialNumber", None)
    for dependency in bom.get("dependencies", []):
        if old_ref is not None and dependency.get("ref") == old_ref:
            dependency["ref"] = ref
    return bom


def name_projects(bom, dependencies, public_base_url):
    """Gives each module of this repository the library was built with the coordinates the library's POM declares for it.

    dependencies are the POM's, as group:artifact:version:scope. A module the POM does not declare keeps its name.
    """
    declared = {name: (group, version) for group, name, version, _ in (entry.split(":") for entry in dependencies)}
    references = {}
    for component in bom.get("components", []):
        if PROJECT_MARK not in component.get("purl", "") or component["name"] not in declared:
            continue
        group, version = declared[component["name"]]
        ref = package_url(group, component["name"], version, "aar", public_base_url)
        references[component["bom-ref"]] = ref
        component.update({"bom-ref": ref, "group": group, "version": version, "purl": ref})
    for dependency in bom.get("dependencies", []):
        dependency["ref"] = references.get(dependency["ref"], dependency["ref"])
        if "dependsOn" in dependency:
            dependency["dependsOn"] = [references.get(ref, ref) for ref in dependency["dependsOn"]]
    return bom


def unnamed_projects(bom):
    """Problems for the modules of this repository that are still listed under the name they have only here."""
    return [f"the SBOM lists {component['purl']}, which is published nowhere; the POM declares no such library" for component in bom.get("components", []) if PROJECT_MARK in component.get("purl", "")]


def merge_fragment(bom, fragment):
    """Adds the hand-kept components (the native crash libraries of sdk-native) and their build tools."""
    root_ref = bom["metadata"]["component"]["bom-ref"]
    added = [component["bom-ref"] for component in fragment.get("components", [])]
    bom.setdefault("components", []).extend(fragment.get("components", []))
    dependencies = bom.setdefault("dependencies", [])
    root = next((entry for entry in dependencies if entry.get("ref") == root_ref), None)
    if root is None:
        dependencies.append({"ref": root_ref, "dependsOn": added})
    else:
        root.setdefault("dependsOn", []).extend(added)
    tools = bom["metadata"].setdefault("tools", {"components": []})
    if isinstance(tools, dict):
        tools.setdefault("components", []).extend(fragment.get("tools", []))
    else:
        tools.extend(fragment.get("tools", []))
    return bom


def git_runner(repo_root):
    """Returns a function that runs git in the repository and returns its stdout as bytes."""
    def run(*args):
        return subprocess.run(["git", "-C", str(repo_root), *args], capture_output=True, check=True).stdout
    return run


def check_fragment(fragment, git):
    """Problems when the fragment no longer matches the committed submodule commit or vendored file (git blobs, so line endings never matter)."""
    problems = []
    for check in fragment.get("checks", []):
        if check["kind"] == "gitlink":
            fields = git("ls-tree", "HEAD", check["path"]).decode("utf-8").split()
            actual = fields[2] if len(fields) >= 3 else ""
        elif check["kind"] == "blob-sha256":
            actual = hashlib.sha256(git("show", f"HEAD:{check['path']}")).hexdigest()
        else:
            problems.append(f"unknown SBOM fragment check {check['kind']}")
            continue
        if actual != check["expect"]:
            problems.append(f"{check['path']} is {actual or 'missing'}, the SBOM fragment records {check['expect']}; update the fragment")
    return problems


def place_sbom(bom_path, staging_dir, artifact, version, timestamp, public_base_url, fragment=None, dependencies=()):
    """Writes the published SBOM and its checksums into the staging folder and returns its path."""
    bom = normalize(json.loads(Path(bom_path).read_text(encoding="utf-8")), artifact, version, timestamp, public_base_url)
    name_projects(bom, dependencies, public_base_url)
    if fragment is not None:
        merge_fragment(bom, fragment)
    target = Path(staging_dir) / artifact.folder(version) / f"{artifact.base_name(version)}-cyclonedx.json"
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes((json.dumps(bom, indent=2) + "\n").encode("utf-8"))
    write_checksums(target)
    return target
