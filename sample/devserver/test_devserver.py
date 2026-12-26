import io
import json
import unittest
from contextlib import redirect_stderr, redirect_stdout
from unittest.mock import Mock

from devserver import Handler


class DevServerTest(unittest.TestCase):
    def request(self, path, body="", headers=()):
        data = body.encode()
        method = "POST" if data else "GET"
        lines = [f"{method} {path} HTTP/1.1", "Connection: close", f"Content-Length: {len(data)}", *headers]
        connection = Mock()
        connection.makefile.return_value = io.BytesIO(("\r\n".join(lines) + "\r\n\r\n").encode() + data)
        response = io.BytesIO()
        connection.sendall.side_effect = response.write
        with redirect_stdout(io.StringIO()) as stdout, redirect_stderr(io.StringIO()) as stderr:
            Handler(connection, ("127.0.0.1", 0), None)
        for output in (stdout.getvalue(), stderr.getvalue(), response.getvalue().decode()):
            self.assertNotIn("SENSITIVE", output)
        return json.loads(stdout.getvalue()), json.loads(response.getvalue().split(b"\r\n\r\n", 1)[1])

    def test_credentials_are_masked_before_logging_or_echoing(self):
        record, echo = self.request(
            "/echo?rv=a%20b&%74oken=SENSITIVE&rv=2&apiKey=SENSITIVE",
            '{"users":[{"passWord":"SENSITIVE","password":"duplicate"}]}',
            ["Authorization: Bearer SENSITIVE", "X-API-Key: SENSITIVE", "Cookie: SENSITIVE",
             "x-api-key: SENSITIVE", "X-Auth-Token: SENSITIVE", "X-Hopi-Rule: yes"],
        )
        self.assertEqual(record, echo)
        self.assertEqual(echo["path"], "/echo?rv=a%20b&%74oken=<redacted>&rv=2&apiKey=<redacted>")
        self.assertEqual(echo["body"], "<redacted>")
        self.assertEqual(echo["headers"][-1], ["X-Hopi-Rule", "yes"])
        self.assertEqual([v for _, v in echo["headers"][-6:-1]], ["<redacted>"] * 5)

    def test_nested_parameters_and_url_headers(self):
        path = "/echo?user%5Bpassword%5D=SENSITIVE&rv=1;session_token=SENSITIVE"
        _, echo = self.request(path, '{"privateKey":"SENSITIVE"}', [
            "Referer: https://user:SENSITIVE@localhost/?token=SENSITIVE",
            "Content-Location: /next#/route?access_token=SENSITIVE",
        ])
        self.assertEqual(echo["path"], "/echo?user%5Bpassword%5D=<redacted>&rv=1;session_token=<redacted>")
        self.assertEqual(echo["headers"][-2][1], "https://<redacted>@localhost/?token=<redacted>")
        self.assertEqual(echo["headers"][-1][1], "/next#/route?access_token=<redacted>")

    def test_form_and_invalid_bodies_and_error_paths(self):
        _, echo = self.request("/echo", "a=1&otp=SENSITIVE&client_secret=SENSITIVE", ["Content-Type: application/x-www-form-urlencoded"])
        self.assertEqual(echo["body"], "a=1&otp=<redacted>&client_secret=<redacted>")
        for body in ('{"token":"SENSITIVE"', "SENSITIVE"):
            _, echo = self.request("/echo", body)
            self.assertEqual(echo["body"], "<redacted>")
        for body in ("", "{}"):
            _, error = self.request("/missing?access_token=SENSITIVE", body)
            self.assertEqual(error["path"], "/missing?access_token=<redacted>")

    def test_safe_json_preserves_formatting_and_nested_url_credentials_are_omitted(self):
        body = '{"code":"BR", "key":"name","page":2}'
        _, echo = self.request("/echo?next=https%3A%2F%2Fuser%3ASENSITIVE%40localhost", body)
        self.assertEqual(echo["body"], body)
        self.assertEqual(echo["path"], "/echo?next=<redacted>")

    def test_verification_compares_values_without_reflecting_the_tag(self):
        body = '{"event":"verify", "n":2}'

        def verify(value):
            return self.request("/echo", body, ["X-Hopi-Verify: uc-post-echo", "Content-Type: application/octet-stream",
                                                "Authorization: Bearer SENSITIVE" + value])

        first, echo = verify("a")
        again, _ = verify("a")
        other, other_echo = verify("b")
        self.assertEqual(body, echo["body"])
        self.assertEqual(first["wireTag"], again["wireTag"])
        self.assertNotEqual(first["wireTag"], other["wireTag"])
        self.assertNotIn("wireTag", echo)
        self.assertEqual(echo, other_echo)
