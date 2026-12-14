"""Contracts for the HTTPS Maven mirror fallback and dependency verification."""

from __future__ import annotations

import re
from pathlib import Path
from xml.etree import ElementTree

ROOT = Path(__file__).resolve().parents[2]
GRADLE_PROPERTIES = ROOT / "gradle.properties"
MIRROR_FILES = (
    ROOT / "settings.gradle.kts",
    ROOT / "build-logic/settings.gradle.kts",
    ROOT / "build-logic/build.gradle.kts",
    ROOT / "build-logic/src/main/kotlin/erp.service-conventions.gradle.kts",
)
MIRROR_BLOCK = re.compile(
    r"maven\s*\{\s*"
    r'name\s*=\s*"GoogleMavenCentral"\s*'
    r'url\s*=\s*uri\("([^"]+)"\)\s*'
    r"allowInsecureContinueWhenDisabled\.set\(true\)\s*"
    r"\}",
    re.MULTILINE,
)
VERIFICATION_NAMESPACE = {
    "v": "https://schema.gradle.org/dependency-verification",
}


def test_all_gradle_mirror_blocks_use_https_and_explicit_fallback() -> None:
    blocks = []
    for path in MIRROR_FILES:
        text = path.read_text(encoding="utf-8")
        blocks.extend((path, match) for match in MIRROR_BLOCK.finditer(text))
        assert "mavenCentral()" in text, path
        assert "allowInsecureProtocol" not in text, path

    assert len(blocks) == 5
    assert all(url.startswith("https://") for _, match in blocks for url in (match.group(1),))


def test_dependency_verification_covers_metadata_and_artifacts() -> None:
    assert "org.gradle.dependency.verification=strict" in GRADLE_PROPERTIES.read_text(
        encoding="utf-8"
    )
    metadata = ElementTree.parse(ROOT / "gradle/verification-metadata.xml").getroot()
    configuration = metadata.find("v:configuration", VERIFICATION_NAMESPACE)
    assert configuration is not None
    assert configuration.findtext("v:verify-metadata", namespaces=VERIFICATION_NAMESPACE) == "true"
    assert (
        configuration.findtext("v:verify-signatures", namespaces=VERIFICATION_NAMESPACE) == "false"
    )
    assert not metadata.findall(".//v:trusted-artifacts/v:trust", VERIFICATION_NAMESPACE)

    artifacts = metadata.findall(".//v:artifact", VERIFICATION_NAMESPACE)
    checksums = metadata.findall(".//v:artifact/v:sha256", VERIFICATION_NAMESPACE)
    assert artifacts
    assert len(checksums) == len(artifacts)
    assert all(re.fullmatch(r"[0-9a-f]{64}", checksum.attrib["value"]) for checksum in checksums)
