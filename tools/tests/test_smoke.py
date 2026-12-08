"""Smoke tests for the portal-tools Python 3.13 environment."""

import importlib
import sys

import yaml


def test_python_version() -> None:
    """Verify the tools environment runs on Python 3.13.x."""
    assert (3, 13) <= sys.version_info < (3, 14)


def test_pyyaml_safe_loader() -> None:
    """Verify PyYAML SafeLoader is available and parses YAML."""
    parsed = yaml.load("service: portal-tools\nenabled: true\n", Loader=yaml.SafeLoader)
    assert parsed == {"service": "portal-tools", "enabled": True}


def test_portal_tools_packages_importable() -> None:
    """Verify portal_tools and its subpackages are importable."""
    for module_name in (
        "portal_tools",
        "portal_tools.checks",
        "portal_tools.delivery",
        "portal_tools.frontend",
        "portal_tools.infra",
    ):
        module = importlib.import_module(module_name)
        assert module is not None
