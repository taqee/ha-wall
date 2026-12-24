"""Run: pip install pytest-homeassistant-custom-component && pytest tests/hawall"""
from pathlib import Path

import pytest

pytest_plugins = "pytest_homeassistant_custom_component"

# The plugin ships its own custom_components package; add ours to it.
import sys  # noqa: E402

import pytest_homeassistant_custom_component as _phcc  # noqa: E402

sys.path.insert(0, str(Path(_phcc.__file__).parent / "testing_config"))
import custom_components as _cc  # noqa: E402

_cc.__path__.append(str(Path(__file__).resolve().parents[2] / "custom_components"))


@pytest.fixture(autouse=True)
def auto_enable_custom_integrations(enable_custom_integrations):
    yield


@pytest.fixture(autouse=True)
def no_github(request, monkeypatch):
    """No release on GitHub, unless the test mocks the HTTP calls itself."""
    if "aioclient_mock" not in request.fixturenames:
        from custom_components.hawall.releases import ReleaseChecker

        async def none(self):
            return None

        monkeypatch.setattr(ReleaseChecker, "_github_latest", none)
