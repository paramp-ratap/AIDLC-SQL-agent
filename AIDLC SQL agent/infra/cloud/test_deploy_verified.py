# Learning walkthrough: Unit tests mock the deployment HTTP protocol to verify exact-commit checks and error handling without deploying a service.
import contextlib
import io
import json
import os
from unittest import TestCase, main
from unittest.mock import MagicMock, patch
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit

import deploy_verified


COMMIT = "a" * 40
HOOK = "https://api.render.com/deploy/srv-example?key=example-test-key"


def response(status, body):
    result = MagicMock()
    result.__enter__.return_value = result
    result.status = status
    result.read.return_value = json.dumps(body).encode()
    return result


class DeployVerifiedTest(TestCase):
    def test_waits_for_exact_commit_and_does_not_log_hook(self):
        replies = [response(200, {"deploy": {"id": "dep-example"}}),
                   response(200, {"status": "UP", "commit": "b" * 40}),
                   response(200, {"status": "UP", "commit": COMMIT})]
        output = io.StringIO()
        with patch.dict(os.environ, EXPECTED_COMMIT=COMMIT, RENDER_DEPLOY_HOOK_URL=HOOK), \
                patch.object(deploy_verified, "urlopen", side_effect=replies) as http, \
                patch.object(deploy_verified.time, "sleep"), contextlib.redirect_stdout(output):
            deploy_verified.main()

        submitted = http.call_args_list[0].args[0]
        self.assertEqual(submitted.method, "POST")
        self.assertEqual(parse_qs(urlsplit(submitted.full_url).query)["ref"], [COMMIT])
        self.assertEqual([call.args[0] for call in http.call_args_list[1:]],
                         [deploy_verified.HEALTH_URL, deploy_verified.HEALTH_URL])
        self.assertIn(f"Verified live commit {COMMIT}", output.getvalue())
        self.assertNotIn("example-test-key", output.getvalue())

    def test_rejects_queued_deploy_without_polling_old_release(self):
        with patch.dict(os.environ, EXPECTED_COMMIT=COMMIT, RENDER_DEPLOY_HOOK_URL=HOOK), \
                patch.object(deploy_verified, "urlopen", return_value=response(202, {})) as http, \
                self.assertRaisesRegex(SystemExit, "HTTP 202"):
            deploy_verified.main()
        self.assertEqual(http.call_count, 1)

    def test_rejects_wrong_host_before_transmitting_credential(self):
        with patch.dict(os.environ, EXPECTED_COMMIT=COMMIT, RENDER_DEPLOY_HOOK_URL="https://example.org/deploy/srv-example?key=example-test-key"), \
                patch.object(deploy_verified, "urlopen") as http, \
                self.assertRaisesRegex(SystemExit, "Configure the Render deploy hook"):
            deploy_verified.main()
        http.assert_not_called()

    def test_http_failure_reports_status_without_hook(self):
        failure = HTTPError(HOOK, 401, "Unauthorized", None, io.BytesIO(b""))
        with patch.dict(os.environ, EXPECTED_COMMIT=COMMIT, RENDER_DEPLOY_HOOK_URL=HOOK), \
                patch.object(deploy_verified, "urlopen", side_effect=failure), \
                self.assertRaisesRegex(SystemExit, "Render rejected deployment with HTTP 401") as error:
            deploy_verified.main()
        self.assertNotIn("example-test-key", str(error.exception))


if __name__ == "__main__":
    main()
