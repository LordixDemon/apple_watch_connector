#!/usr/bin/env python3
"""
Desktop WatchConnectivity plugin demo client (Linux Unix socket + Windows Named Pipe).

Usage:
  export AW_WC_TOKEN="<64-hex-token-from-companion>"
  python3 wc_plugin_demo.py ping
  python3 wc_plugin_demo.py send-message '{"greeting":"hello"}' --expects-reply
  python3 wc_plugin_demo.py reply-message --request-id <id> --json '{"ok":true}'
  python3 wc_plugin_demo.py update-context '{"theme":"amber"}'
  python3 wc_plugin_demo.py transfer-userinfo '{"stepGoal":10000}'
  python3 wc_plugin_demo.py transfer-file ./note.txt --metadata '{"kind":"note"}'
  python3 wc_plugin_demo.py listen
"""

from __future__ import annotations

import argparse
import base64
import json
import os
import socket
import sys
from pathlib import Path
from typing import Any


class JsonLineTransport:
    """Line-delimited JSON transport over Unix domain socket (Linux) or Named Pipe (Windows)."""

    def __init__(self, endpoint: str) -> None:
        self.endpoint = endpoint
        self._sock: socket.socket | None = None
        self._rfile: Any = None
        self._wfile: Any = None
        if os.name == "nt" and endpoint.startswith("\\\\.\\pipe\\"):
            # Windows Named Pipe opened as binary read/write file handle.
            handle = open(endpoint, "r+b", buffering=0)
            self._rfile = handle
            self._wfile = handle
        else:
            sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            sock.settimeout(10.0)
            sock.connect(endpoint)
            self._sock = sock
            self._rfile = sock.makefile("rb")
            self._wfile = sock.makefile("wb")

    def send(self, payload: dict[str, Any]) -> None:
        line = (json.dumps(payload, separators=(",", ":")) + "\n").encode("utf-8")
        self._wfile.write(line)
        self._wfile.flush()

    def recv(self) -> dict[str, Any] | None:
        raw = self._rfile.readline()
        if not raw:
            return None
        return json.loads(raw.decode("utf-8"))

    def set_timeout(self, seconds: float | None) -> None:
        if self._sock is not None:
            self._sock.settimeout(seconds)

    def close(self) -> None:
        try:
            if self._rfile is not None:
                self._rfile.close()
        finally:
            if self._wfile is not None and self._wfile is not self._rfile:
                self._wfile.close()
            if self._sock is not None:
                self._sock.close()


def default_endpoint() -> str:
    override = os.environ.get("AW_WC_SOCKET_PATH")
    if override:
        return override
    if os.name == "nt":
        raise SystemExit(
            "On Windows, pass --endpoint '\\\\.\\pipe\\watch-companion-wc-<SID>' "
            "(copied from Apple Watch Companion -> Plugin Connectivity)."
        )
    runtime_dir = os.environ.get("XDG_RUNTIME_DIR")
    if not runtime_dir:
        raise SystemExit("Set XDG_RUNTIME_DIR or pass --endpoint /path/to/wc.sock")
    return str(Path(runtime_dir) / "watch-companion" / "wc.sock")


def authenticate(transport: JsonLineTransport, token: str) -> dict[str, Any]:
    transport.send({"op": "auth", "token": token})
    ack = transport.recv()
    if not ack or not ack.get("ok"):
        err = ack.get("error") if isinstance(ack, dict) else "NO_RESPONSE"
        raise SystemExit(f"Authentication failed: {err}")
    return ack


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Apple Watch WatchConnectivity Desktop Plugin Demo"
    )
    parser.add_argument(
        "--endpoint",
        help="Unix socket path (Linux) or Named Pipe path (Windows)",
    )
    parser.add_argument(
        "--token",
        help="64-hex plugin client token (defaults to AW_WC_TOKEN env var)",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    sub.add_parser("ping", help="Verify authenticated IPC connection")
    sub.add_parser("listen", help="Stream real-time WatchConnectivity events")

    p_msg = sub.add_parser("send-message", help="Send a JSON dictionary message (<= 64 KiB)")
    p_msg.add_argument("json_payload", help="JSON object string")
    p_msg.add_argument("--expects-reply", action="store_true")

    p_reply = sub.add_parser(
        "reply-message",
        help="Reply to an inbound Watch sendMessage/sendMessageData request",
    )
    p_reply.add_argument(
        "--request-id",
        required=True,
        help="Inbound Watch requestId token (1..128 non-control chars)",
    )
    reply_payload = p_reply.add_mutually_exclusive_group()
    reply_payload.add_argument("--json", help="UTF-8 JSON object string for dictionary reply")
    reply_payload.add_argument("--data-b64", help="Base64 payload for binary reply")
    p_reply.add_argument(
        "--error-code",
        type=int,
        default=0,
        help="Optional WCErrorDomain code (0 or 7001..7019; default 0)",
    )

    p_ctx = sub.add_parser("update-context", help="Update applicationContext (<= 256 KiB)")
    p_ctx.add_argument("json_payload", help="JSON object string")

    p_ui = sub.add_parser("transfer-userinfo", help="Queue background userInfo (<= 64 KiB)")
    p_ui.add_argument("json_payload", help="JSON object string")

    p_file = sub.add_parser("transfer-file", help="Transfer a regular file (<= 16 MiB)")
    p_file.add_argument("file_path", help="Path to regular file")
    p_file.add_argument("--metadata", help="Optional JSON object metadata (<= 32 KiB)")

    p_cancel = sub.add_parser("cancel-transfer", help="Cancel an active file transfer")
    p_cancel.add_argument("transfer_id", help="Transfer UUID")

    args = parser.parse_args()
    token = (args.token or os.environ.get("AW_WC_TOKEN") or "").strip().lower()
    if len(token) != 64 or any(c not in "0123456789abcdef" for c in token):
        raise SystemExit("Missing or invalid 64-hex token (set AW_WC_TOKEN or --token).")

    endpoint = args.endpoint or default_endpoint()
    transport = JsonLineTransport(endpoint)
    try:
        ack = authenticate(transport, token)
        res_dir = ack.get("resourcesDir")
        extra = f" resourcesDir={res_dir}" if res_dir else ""
        print(
            f"Authenticated binding={ack.get('bindingId')} "
            f"watchApp={ack.get('watchAppBundleId')} pair={ack.get('pairId')}{extra}"
        )

        if args.command == "ping":
            transport.send({"op": "ping"})
            print(json.dumps(transport.recv(), indent=2))
        elif args.command == "send-message":
            b64 = base64.b64encode(args.json_payload.encode("utf-8")).decode("ascii")
            transport.send(
                {
                    "op": "sendMessage",
                    "payloadB64": b64,
                    "expectsReply": bool(args.expects_reply),
                    "dictionaryMessage": True,
                }
            )
            print(json.dumps(transport.recv(), indent=2))
        elif args.command == "reply-message":
            if args.error_code != 0 and not (7001 <= args.error_code <= 7019):
                raise SystemExit("--error-code must be 0 or 7001..7019.")
            req: dict[str, Any] = {
                "op": "replyMessage",
                "requestId": args.request_id,
                "errorCode": args.error_code,
            }
            if args.error_code == 0:
                if args.json is not None:
                    req["dictionaryMessage"] = True
                    req["payloadB64"] = base64.b64encode(
                        args.json.encode("utf-8")
                    ).decode("ascii")
                elif args.data_b64 is not None:
                    req["dictionaryMessage"] = False
                    req["payloadB64"] = args.data_b64
                else:
                    raise SystemExit(
                        "reply-message requires --json or --data-b64 when --error-code is 0."
                    )
            else:
                req["dictionaryMessage"] = args.data_b64 is None
            transport.send(req)
            print(json.dumps(transport.recv(), indent=2))
        elif args.command == "update-context":
            b64 = base64.b64encode(args.json_payload.encode("utf-8")).decode("ascii")
            transport.send({"op": "updateApplicationContext", "payloadB64": b64})
            print(json.dumps(transport.recv(), indent=2))
        elif args.command == "transfer-userinfo":
            b64 = base64.b64encode(args.json_payload.encode("utf-8")).decode("ascii")
            transport.send({"op": "transferUserInfo", "payloadB64": b64})
            print(json.dumps(transport.recv(), indent=2))
        elif args.command == "transfer-file":
            resolved = str(Path(args.file_path).resolve())
            req: dict[str, Any] = {"op": "transferFile", "filePath": resolved}
            if args.metadata:
                req["metadataJson"] = args.metadata
            transport.send(req)
            print(json.dumps(transport.recv(), indent=2))
        elif args.command == "cancel-transfer":
            transport.send({"op": "cancelTransfer", "transferId": args.transfer_id})
            print(json.dumps(transport.recv(), indent=2))
        elif args.command == "listen":
            transport.set_timeout(None)
            print("Listening for WatchConnectivity events (Ctrl+C to stop)...")
            while True:
                ev = transport.recv()
                if ev is None:
                    print("Disconnected by companion.")
                    break
                print(json.dumps(ev))
    except KeyboardInterrupt:
        pass
    finally:
        transport.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
