"""aria2, which downloads one file over many connections at once.

The installer carries aria2c.exe (build.ps1 fetches it from the aria2
project's own GitHub release); a copy on PATH works too. Without it,
downloads use yt-dlp's single connection as before.
"""

from __future__ import annotations

import hashlib
import shutil
import sys
import tempfile
import zipfile
from pathlib import Path
from typing import Optional
from urllib.request import Request, urlopen

ARCHIVE_URL = "https://github.com/aria2/aria2/releases/download/release-1.37.0/aria2-1.37.0-win-64bit-build1.zip"
# GitHub publishes no checksum for this release, so this is aria2c.exe's own SHA-256,
# taken from the copy winget installs (winget checks the archive's hash).
EXE_SHA256 = "be2099c214f63a3cb4954b09a0becd6e2e34660b886d4c898d260febfe9d70c2"


def install_dir() -> Path:
    base = Path(sys.executable).resolve().parent if getattr(sys, "frozen", False) else Path(__file__).resolve().parent
    return base / "aria2"


def find_aria2c() -> Optional[str]:
    """The bundled aria2c.exe, else one on PATH, else None."""
    bundled = install_dir() / "aria2c.exe"
    return str(bundled) if bundled.is_file() else shutil.which("aria2c")


def download_aria2() -> Path:
    """Fetch aria2c.exe and its licence into install_dir(). Used by build.ps1."""
    temp_dir = Path(tempfile.mkdtemp(prefix="aria2_dl_"))
    archive = temp_dir / "aria2.zip"
    try:
        request = Request(ARCHIVE_URL, headers={"User-Agent": "video-batch-downloader"})
        with urlopen(request, timeout=120) as response, archive.open("wb") as handle:
            shutil.copyfileobj(response, handle)
        wanted = {"aria2c.exe": "aria2c.exe", "copying": "LICENSE.txt", "license.openssl": "LICENSE.OpenSSL.txt"}
        with zipfile.ZipFile(archive) as zf:
            # Flatten to known filenames rather than trusting the archive's paths.
            files = {wanted[Path(m.filename).name.lower()]: zf.read(m) for m in zf.infolist()
                     if Path(m.filename).name.lower() in wanted}
        if hashlib.sha256(files.get("aria2c.exe", b"")).hexdigest() != EXE_SHA256:
            raise RuntimeError("The downloaded aria2c.exe did not match the expected SHA-256; it was discarded.")
        target = install_dir()
        target.mkdir(parents=True, exist_ok=True)
        for name, data in files.items():
            (target / name).write_bytes(data)
        return target / "aria2c.exe"
    finally:
        shutil.rmtree(temp_dir, ignore_errors=True)
