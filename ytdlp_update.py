"""Keep yt-dlp current without rebuilding the app.

The yt-dlp frozen into the exe ages from the day it is built, and YouTube
changes often enough that a copy a month or two old starts failing. So the
app fetches the newest yt-dlp wheel from PyPI (checked against the SHA-256
PyPI publishes), unpacks it into a folder beside itself, and puts that folder
first on sys.path at the next launch. The bundled copy stays as the fallback:
if the downloaded one will not import, it is thrown away and the bundled one
is used instead.

yt-dlp-ejs, the package of JavaScript that yt-dlp hands to Deno or Node to
answer YouTube's playback challenges, travels with yt-dlp at a pinned version,
so it is fetched alongside it.
"""

from __future__ import annotations

import hashlib
import io
import json
import logging
import re
import shutil
import sys
import time
import zipfile
from pathlib import Path
from types import ModuleType
from typing import Any, Optional
from urllib.request import Request, urlopen

from version import APP_VERSION, version_key

PYPI_JSON = "https://pypi.org/pypi/{name}/json"
PYPI_VERSION_JSON = "https://pypi.org/pypi/{name}/{version}/json"
USER_AGENT = "video-batch-downloader"
CHECK_EVERY = 24 * 60 * 60          # seconds between automatic checks
RETRY_AFTER_FAILURE = 60 * 60       # a failed download earns an early re-check
CURRENT_FILE = "current.json"
STATE_FILE = "state.json"
PACKAGES = {"yt-dlp": "yt_dlp", "yt-dlp-ejs": "yt_dlp_ejs"}

log = logging.getLogger("video_batch_downloader")

# Set by import_yt_dlp(): what is running and where it came from.
active_version = ""
active_source = ""      # "updated" or "bundled"
activation_error = ""   # why a downloaded copy was set aside, if one was


def app_dir() -> Path:
    frozen = getattr(sys, "frozen", False)
    return Path(sys.executable).resolve().parent if frozen else Path(__file__).resolve().parent


def update_root() -> Path:
    return app_dir() / "yt-dlp"


def _read_json(path: Path) -> dict[str, Any]:
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        return data if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return {}


def _write_json(path: Path, data: dict[str, Any]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(data, indent=2), encoding="utf-8")
    temp.replace(path)


# ------------------------------------------------------------------ activation
def _installed() -> Optional[tuple[str, Path]]:
    """The downloaded yt-dlp to use, as (version, folder), if there is one."""
    current = _read_json(update_root() / CURRENT_FILE)
    version, folder = str(current.get("version") or ""), str(current.get("folder") or "")
    if not version or not folder:
        return None
    # A new release of the app bundles a fresh yt-dlp, which may well be newer
    # than what was downloaded for the old one; start over from the bundle.
    if current.get("app_version") != APP_VERSION:
        return None
    path = update_root() / folder
    if not (path / "yt_dlp" / "__init__.py").is_file():
        return None
    return version, path


def _purge_modules() -> None:
    for name in [n for n in sys.modules if n == "yt_dlp" or n.startswith(("yt_dlp.", "yt_dlp_ejs"))]:
        del sys.modules[name]


def import_yt_dlp() -> ModuleType:
    """Import yt-dlp, preferring a downloaded update over the bundled copy.

    Safe to call more than once: later calls return the module already loaded.
    """
    global active_version, active_source, activation_error
    if "yt_dlp" in sys.modules:
        return sys.modules["yt_dlp"]
    found = _installed()
    if found is not None:
        version, folder = found
        entry = str(folder)
        sys.path.insert(0, entry)
        try:
            import yt_dlp  # noqa: F401  (the copy in `folder`)
            from yt_dlp.version import __version__
            active_version, active_source = str(__version__), "updated"
            return sys.modules["yt_dlp"]
        except Exception as exc:
            # A newer yt-dlp that needs something this build lacks: forget it
            # so it is not tried again, and carry on with the bundled one.
            activation_error = f"{exc.__class__.__name__}: {exc}"
            log.warning("Downloaded yt-dlp %s failed to load, using the bundled one: %s",
                        version, activation_error)
            while entry in sys.path:
                sys.path.remove(entry)
            _purge_modules()
            _forget(bad_version=version)
    import yt_dlp
    from yt_dlp.version import __version__
    active_version, active_source = str(__version__), "bundled"
    return yt_dlp


def _forget(bad_version: str = "") -> None:
    root = update_root()
    try:
        (root / CURRENT_FILE).unlink(missing_ok=True)
    except OSError:
        pass
    if bad_version:
        state = _read_json(root / STATE_FILE)
        state["bad_version"] = bad_version
        try:
            _write_json(root / STATE_FILE, state)
        except OSError:
            pass


def pending_version() -> str:
    """A downloaded yt-dlp newer than the running one, waiting for a restart."""
    found = _installed()
    if found and version_key(found[0]) > version_key(active_version):
        return found[0]
    return ""


# ---------------------------------------------------------------------- update
def _get_json(url: str, timeout: int = 20) -> dict[str, Any]:
    with urlopen(Request(url, headers={"User-Agent": USER_AGENT, "Accept": "application/json"}),
                 timeout=timeout) as response:
        return json.loads(response.read().decode("utf-8"))


def _python_ok(requires: str) -> bool:
    """Honour the simple ">=3.10" style of Requires-Python that yt-dlp uses."""
    for clause in (c.strip() for c in (requires or "").split(",")):
        match = re.fullmatch(r">=\s*([\d.]+)", clause)
        if match and sys.version_info[:3] < version_key(match.group(1)):
            return False
    return True


def _wheel(release: dict[str, Any]) -> dict[str, Any]:
    for file in release.get("urls") or ():
        if file.get("packagetype") == "bdist_wheel" and str(file.get("filename", "")).endswith("-none-any.whl"):
            return file
    raise RuntimeError("PyPI did not list a pure-Python wheel.")


def _fetch_wheel(file: dict[str, Any]) -> zipfile.ZipFile:
    expected = str((file.get("digests") or {}).get("sha256") or "").lower()
    if len(expected) != 64:
        raise RuntimeError("PyPI did not publish a SHA-256 for the wheel.")
    with urlopen(Request(file["url"], headers={"User-Agent": USER_AGENT}), timeout=120) as response:
        data = response.read()
    actual = hashlib.sha256(data).hexdigest()
    if actual != expected:
        raise RuntimeError(f"The yt-dlp download did not match PyPI's checksum "
                           f"(expected {expected[:12]}…, got {actual[:12]}…).")
    return zipfile.ZipFile(io.BytesIO(data))


def _extract(wheel: zipfile.ZipFile, package: str, destination: Path) -> None:
    prefix = package + "/"
    for member in wheel.infolist():
        name = member.filename
        if member.is_dir() or not name.startswith(prefix) or ".." in Path(name).parts:
            continue
        out = destination / name
        out.parent.mkdir(parents=True, exist_ok=True)
        with wheel.open(member) as src, out.open("wb") as dst:
            shutil.copyfileobj(src, dst)
    if not (destination / package / "__init__.py").is_file():
        raise RuntimeError(f"The wheel did not contain {package}.")


def _pinned_ejs(wheel: zipfile.ZipFile) -> str:
    """The yt-dlp-ejs version this yt-dlp release asks for, from its METADATA."""
    for name in wheel.namelist():
        if name.endswith(".dist-info/METADATA"):
            text = wheel.read(name).decode("utf-8", "replace")
            match = re.search(r"^Requires-Dist:\s*yt-dlp-ejs\s*==\s*([\w.]+)", text, re.MULTILINE)
            return match.group(1) if match else ""
    return ""


def due(force: bool = False, max_age: Optional[float] = None) -> bool:
    """Whether a check is worth making now.

    max_age overrides the usual daily interval: a download that just failed
    asks again after an hour, since a fix may have been released since.
    """
    if force:
        return True
    state = _read_json(update_root() / STATE_FILE)
    last = float(state.get("last_check") or 0)
    wait = RETRY_AFTER_FAILURE if state.get("last_error") else CHECK_EVERY
    if max_age is not None:
        wait = min(wait, max_age)
    return time.time() - last >= wait


def check_and_install(force: bool = False, max_age: Optional[float] = None) -> str:
    """Fetch a newer yt-dlp if PyPI has one. Blocking; run it off the GUI thread.

    Returns the version installed for the next launch, or "" when there was
    nothing to do. Raises when the check or the download failed.
    """
    if not due(force, max_age):
        return ""
    root = update_root()
    state = _read_json(root / STATE_FILE)
    state["last_check"] = time.time()
    try:
        latest = _get_json(PYPI_JSON.format(name="yt-dlp"))
        info = latest.get("info") or {}
        version = str(info.get("version") or "")
        if not version:
            raise RuntimeError("PyPI did not say which yt-dlp is newest.")
        installed = _installed()
        newest_here = max((active_version, installed[0] if installed else ""), key=version_key)
        # A version that failed to load is not fetched again on its own; asking
        # by hand (force) gives it another go.
        skip_bad = version == state.get("bad_version") and not force
        if version_key(version) <= version_key(newest_here) or skip_bad:
            state.pop("last_error", None)
            _write_json(root / STATE_FILE, state)
            return ""
        if not _python_ok(str(info.get("requires_python") or "")):
            raise RuntimeError(f"yt-dlp {version} needs a newer Python than this build has.")

        folder = f"yt-dlp-{version}"
        staging = root / f"{folder}.partial"
        shutil.rmtree(staging, ignore_errors=True)
        staging.mkdir(parents=True)
        wheel = _fetch_wheel(_wheel(latest))
        _extract(wheel, "yt_dlp", staging)
        ejs = _pinned_ejs(wheel)
        if ejs:
            try:
                ejs_release = _get_json(PYPI_VERSION_JSON.format(name="yt-dlp-ejs", version=ejs))
                _extract(_fetch_wheel(_wheel(ejs_release)), "yt_dlp_ejs", staging)
            except Exception as exc:  # yt-dlp still works without it, less well on YouTube
                log.warning("Could not fetch yt-dlp-ejs %s: %s", ejs, exc)

        final = root / folder
        shutil.rmtree(final, ignore_errors=True)
        staging.replace(final)
        previous = _read_json(root / CURRENT_FILE).get("folder")
        _write_json(root / CURRENT_FILE, {"version": version, "folder": folder, "app_version": APP_VERSION})
        # The copy in use right now cannot be deleted from under the running
        # app; anything older than that can go.
        keep = {folder, str(previous or "")}
        for old in root.glob("yt-dlp-*"):
            if old.is_dir() and old.name not in keep:
                shutil.rmtree(old, ignore_errors=True)
        state.pop("last_error", None)
        state.pop("bad_version", None)
        _write_json(root / STATE_FILE, state)
        log.info("Downloaded yt-dlp %s; it is used from the next launch.", version)
        return version
    except Exception as exc:
        state["last_error"] = str(exc) or exc.__class__.__name__
        try:
            _write_json(root / STATE_FILE, state)
        except OSError:
            pass
        raise
