"""The app's own version. Keep in step with pyproject.toml and installer.iss."""

APP_VERSION = "0.10.0"
GITHUB_REPO = "KavumaHakim/video-batch-downloader"


def version_key(text: str) -> tuple[int, ...]:
    """"v0.10.0" or "2026.08.19" -> a tuple that compares the way versions do.

    Anything after the numeric part (a "-beta" suffix, a ".dev0") is dropped:
    a pre-release then ranks with its final version, never above it.
    """
    numbers: list[int] = []
    for part in text.strip().lstrip("vV").split("."):
        digits = ""
        for ch in part:
            if not ch.isdigit():
                break
            digits += ch
        if not digits:
            break
        numbers.append(int(digits))
        if len(digits) != len(part):
            break
    return tuple(numbers)
