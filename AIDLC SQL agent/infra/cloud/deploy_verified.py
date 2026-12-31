"""Trigger the authorized Render service and verify its exact live Git commit."""
# Learning walkthrough: Triggers a specific Render Git commit using a secret hook and polls the health endpoint until the exact expected commit is live.
import json
import os
import re
import time
from urllib.error import HTTPError, URLError
from urllib.parse import parse_qsl, urlencode, urlsplit, urlunsplit
from urllib.request import Request, urlopen

HEALTH_URL = "https://federate-query-engine.onrender.com/v1/healthz"


def main():
    commit = os.environ.get("EXPECTED_COMMIT", "")
    try:
        hook = urlsplit(os.environ.get("RENDER_DEPLOY_HOOK_URL", ""))
    except ValueError:
        raise SystemExit("Configure the Render deploy hook as a GitHub secret") from None
    params = dict(parse_qsl(hook.query))
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        raise SystemExit("Expected a full Git commit SHA")
    if (hook.scheme != "https" or hook.netloc != "api.render.com"
            or not re.fullmatch(r"/deploy/srv-[a-z0-9]+", hook.path)
            or not params.get("key")):
        raise SystemExit("Configure the Render deploy hook as a GitHub secret")

    # The hook URL is a credential. Never print it, the request or an exception containing it.
    params["ref"] = commit
    url = urlunsplit((hook.scheme, hook.netloc, hook.path, urlencode(params), ""))
    try:
        with urlopen(Request(url, method="POST", data=b""), timeout=30) as response:
            if response.status != 200:
                raise SystemExit(f"Render returned HTTP {response.status}; inspect the deployment dashboard")
            deploy_id = json.load(response).get("deploy", {}).get("id")
    except HTTPError as failure:
        status = failure.code
        failure.close()
        raise SystemExit(f"Render rejected deployment with HTTP {status}") from None
    except (URLError, TimeoutError, ValueError):
        raise SystemExit("Render deployment request failed; inspect the dashboard before retrying") from None
    if not isinstance(deploy_id, str) or not re.fullmatch(r"dep-[a-z0-9]+", deploy_id):
        raise SystemExit("Render did not return a valid deployment ID")
    print(f"Render deployment {deploy_id} accepted for commit {commit}", flush=True)

    started = time.monotonic()
    # Allow the build and startup to progress before polling the public service.
    time.sleep(120)
    while time.monotonic() - started < 540:
        try:
            with urlopen(HEALTH_URL, timeout=30) as response:
                health = json.load(response)
            if health.get("status") == "UP" and health.get("commit") == commit:
                print(f"Verified live commit {commit} in {round(time.monotonic() - started)} seconds", flush=True)
                return
        except HTTPError as failure:
            failure.close()
        except (URLError, TimeoutError, ValueError):
            pass
        time.sleep(15)
    raise SystemExit("Expected commit did not become healthy; inspect Render before retrying")


if __name__ == "__main__":
    main()
