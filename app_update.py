"""Find, download and install new releases of the app from GitHub.

A release is the latest non-draft, non-prerelease GitHub release of the repo.
The download is checked against the SHA-256 GitHub records for the asset;
one without a recorded digest is refused rather than installed unchecked.

How it is installed depends on how the app was installed:
- by the setup program (an uninstaller sits beside the exe): the new
  setup runs with /SILENT into the same folder and starts the app again;
- as the bare exe: the running exe is renamed aside (Windows allows that),
  the new one takes its name and is started, and the old one is deleted on
  the next launch.
Running from source there is nothing to replace; the release page is offered.
"""

from __future__ import annotations

import hashlib
import json
import os
import subprocess
import sys
import tempfile
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any, Callable, Optional
from urllib.request import Request, urlopen

from version import APP_VERSION, GITHUB_REPO, version_key

API_LATEST = f"https://api.github.com/repos/{GITHUB_REPO}/releases/latest"
RELEASES_PAGE = f"https://github.com/{GITHUB_REPO}/releases"
USER_AGENT = "video-batch-downloader"
EXE_NAME = "VideoBatchDownloader.exe"
CHECK_EVERY = 12 * 60 * 60
CHUNK = 256 * 1024
OLD_SUFFIX = ".old"


class Cancelled(Exception):
    pass


@dataclass
class Asset:
    name: str
    url: str
    size: int
    sha256: str


@dataclass
class Release:
    version: str        # "0.11.0"
    title: str
    notes: str
    page: str
    asset: Optional[Asset]   # what this install would download; None from source


FROZEN = bool(getattr(sys, "frozen", False))


def app_dir() -> Path:
    return Path(sys.executable).resolve().parent if FROZEN else Path(__file__).resolve().parent


def installed_by_setup() -> bool:
    return any(app_dir().glob("unins*.exe"))


def can_self_install() -> bool:
    return FROZEN and os.name == "nt"


def _asset_for_this_install(assets: list[dict[str, Any]]) -> Optional[Asset]:
    if not can_self_install():
        return None
    setup = installed_by_setup()
    for item in assets:
        name = str(item.get("name") or "")
        if (setup and name.lower().endswith("-setup.exe")) or (not setup and name == EXE_NAME):
            digest = str(item.get("digest") or "")
            return Asset(name=name, url=str(item.get("browser_download_url") or ""),
                         size=int(item.get("size") or 0),
                         sha256=digest.split(":", 1)[1].lower() if digest.startswith("sha256:") else "")
    return None


def check() -> Optional[Release]:
    """The newest release if it is newer than this app, else None. Blocking."""
    request = Request(API_LATEST, headers={"User-Agent": USER_AGENT, "Accept": "application/vnd.github+json"})
    with urlopen(request, timeout=20) as response:
        data = json.loads(response.read().decode("utf-8"))
    tag = str(data.get("tag_name") or "")
    if not tag or data.get("draft") or data.get("prerelease"):
        return None
    if version_key(tag) <= version_key(APP_VERSION):
        return None
    return Release(
        version=tag.lstrip("vV"),
        title=str(data.get("name") or tag),
        notes=str(data.get("body") or ""),
        page=str(data.get("html_url") or RELEASES_PAGE),
        asset=_asset_for_this_install(list(data.get("assets") or [])),
    )


def download(asset: Asset, progress: Optional[Callable[[int, int], None]] = None,
             cancel: Optional[threading.Event] = None) -> Path:
    """Fetch and verify the asset into a temporary folder. Returns its path."""
    if len(asset.sha256) != 64:
        raise RuntimeError("GitHub has no checksum for this download, so it was not installed. "
                           "Download it from the releases page instead.")
    folder = Path(tempfile.mkdtemp(prefix="vbd_update_"))
    target = folder / asset.name
    digest = hashlib.sha256()
    done = 0
    with urlopen(Request(asset.url, headers={"User-Agent": USER_AGENT}), timeout=60) as response, \
            target.open("wb") as handle:
        total = int(response.headers.get("Content-Length") or asset.size or 0)
        while True:
            if cancel is not None and cancel.is_set():
                raise Cancelled()
            chunk = response.read(CHUNK)
            if not chunk:
                break
            handle.write(chunk)
            digest.update(chunk)
            done += len(chunk)
            if progress:
                progress(done, total)
    if asset.size and done != asset.size:
        raise RuntimeError(f"The download stopped early ({done} of {asset.size} bytes). Try again.")
    if digest.hexdigest() != asset.sha256:
        target.unlink(missing_ok=True)
        raise RuntimeError("The download did not match the checksum GitHub published, "
                           "so it was discarded.")
    return target


def install(downloaded: Path) -> None:
    """Start the new version. The caller must quit the app straight after."""
    flags = getattr(subprocess, "DETACHED_PROCESS", 0) | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
    # Without this the new exe takes itself for a child of this one, and PyInstaller refuses to start it.
    env = {**os.environ, "PYINSTALLER_RESET_ENVIRONMENT": "1"}
    if downloaded.name.lower().endswith("-setup.exe"):
        # /SILENT shows progress but asks nothing; the installer's own [Run]
        # entry starts the app again once it is done.
        subprocess.Popen([str(downloaded), "/SILENT", "/SUPPRESSMSGBOXES", "/NORESTART",
                          "/CLOSEAPPLICATIONS", f"/DIR={app_dir()}"],
                         creationflags=flags, close_fds=True, env=env)
        return
    current = Path(sys.executable).resolve()
    aside = current.with_name(current.name + OLD_SUFFIX)
    aside.unlink(missing_ok=True)
    current.rename(aside)
    try:
        os.replace(downloaded, current)
    except OSError:
        aside.rename(current)          # put things back as they were
        raise
    subprocess.Popen([str(current)], creationflags=flags, close_fds=True, cwd=str(current.parent), env=env)


def clean_leftovers() -> None:
    """Delete the exe a portable update set aside. Call once at startup."""
    if not FROZEN:
        return
    current = Path(sys.executable).resolve()
    aside = current.with_name(current.name + OLD_SUFFIX)
    for _ in range(5):   # the old process may still be on its way out
        try:
            aside.unlink(missing_ok=True)
            return
        except OSError:
            time.sleep(0.5)


def due(last_check: float) -> bool:
    return time.time() - last_check >= CHECK_EVERY
