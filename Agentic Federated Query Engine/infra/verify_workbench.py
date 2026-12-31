"""Launch the packaged API and test the built workbench against real seeded sources."""
# Learning walkthrough: Launches the packaged local API and runs the frontend build and Playwright suite. The process is stopped in finally to avoid leaving a test server behind.
import os
from pathlib import Path
import subprocess

from verify_api import ApiProcess, free_port, ROOT


def main():
    env = os.environ.copy()
    api = ApiProcess()
    try:
        api.start()
        env.update(FQE_API_TARGET=api.base, FQE_FRONTEND_PORT=str(free_port()))
        chrome = Path(r"C:\Program Files\Google\Chrome\Application\chrome.exe")
        if chrome.is_file():
            env.setdefault("FQE_BROWSER_CHANNEL", "chrome")
        npm = "npm.cmd" if os.name == "nt" else "npm"
        subprocess.run([npm, "run", "build"], cwd=ROOT / "frontend", env=env, check=True)
        subprocess.run([npm, "test"], cwd=ROOT / "frontend", env=env, check=True)
    finally:
        api.stop()


if __name__ == "__main__":
    main()
