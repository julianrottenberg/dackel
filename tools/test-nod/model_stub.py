#!/usr/bin/env python3
"""OpenAI-compatible model stub for the Nod test server. It uses
the standard library only.

    model_stub.py <model-stub.json>

Listens on 0.0.0.0:${PORT:-8000}. Nod calls it through an OpenAI-compatible
endpoint connection: GET <url>/models for the catalog and POST <url>/chat/
completions with "stream": true. The first item of "replies" whose "match"
string occurs in what is new in the request, and whose tools the request offers,
answers it with "reply", an OpenAI chat message with "content" or "tool_calls".
Without such an item the answer is 404.
The file keeps to security/schemas/model-stub.schema.json.
"""
import json
import os
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MODEL_ID = os.environ.get("MODEL_ID", "nod-stub")
REPLIES = []


def newest_text(body):
    """What is new since the model's last answer. Nod sends a message of the owner together with
    others of its own, and the owner's is not always the last. Its standing instructions are not
    new."""
    text = []
    for message in reversed(body.get("messages") or []):
        if message.get("role") == "assistant":
            break
        if message.get("role") in ("system", "developer"):
            continue
        content = message.get("content")
        if isinstance(content, list):
            content = "".join(part.get("text", "") for part in content)
        text.append(content or "")
    return "\n".join(reversed(text))


def reply_for(body):
    text = newest_text(body)
    offered = {tool["function"]["name"] for tool in body.get("tools") or []}
    for item in REPLIES:
        # Nod also asks the model about its memory, with the owner's text and without tools.
        called = {call["function"]["name"] for call in item["reply"].get("tool_calls", [])}
        if item["match"] in text and called <= offered:
            return item["reply"]
    return None


def tool_call_chunks(reply):
    return [{"index": index, **call} for index, call in enumerate(reply["tool_calls"])]


def chunk(delta, finish_reason=None):
    return {
        "id": "chatcmpl-stub",
        "object": "chat.completion.chunk",
        "created": 0,
        "model": MODEL_ID,
        "choices": [{"index": 0, "delta": delta, "finish_reason": finish_reason}],
    }


def send_stream(handler, reply):
    handler.send_response(200)
    handler.send_header("Content-Type", "text/event-stream")
    handler.send_header("Cache-Control", "no-cache")
    handler.send_header("Connection", "close")
    handler.end_headers()
    if reply.get("tool_calls"):
        first = chunk(
            {"role": "assistant", "tool_calls": tool_call_chunks(reply)}
        )
        finish = "tool_calls"
    else:
        first = chunk({"role": "assistant", "content": reply.get("content", "")})
        finish = "stop"
    for payload in (
        first,
        chunk({}, finish_reason=finish),
        {
            "id": "chatcmpl-stub",
            "object": "chat.completion.chunk",
            "created": 0,
            "model": MODEL_ID,
            "choices": [],
            "usage": {
                "prompt_tokens": 0,
                "completion_tokens": 0,
                "total_tokens": 0,
            },
        },
    ):
        handler.wfile.write(b"data: " + json.dumps(payload).encode() + b"\n\n")
    handler.wfile.write(b"data: [DONE]\n\n")


def send_completion(handler, reply):
    if reply.get("tool_calls"):
        message = {
            "role": "assistant",
            "content": reply.get("content"),
            "tool_calls": tool_call_chunks(reply),
        }
        finish = "tool_calls"
    else:
        message = {"role": "assistant", "content": reply.get("content", "")}
        finish = "stop"
    body = {
        "id": "chatcmpl-stub",
        "object": "chat.completion",
        "created": 0,
        "model": MODEL_ID,
        "choices": [
            {"index": 0, "message": message, "finish_reason": finish}
        ],
        "usage": {"prompt_tokens": 0, "completion_tokens": 0, "total_tokens": 0},
    }
    payload = json.dumps(body).encode()
    handler.send_response(200)
    handler.send_header("Content-Type", "application/json")
    handler.send_header("Content-Length", str(len(payload)))
    handler.send_header("Connection", "close")
    handler.end_headers()
    handler.wfile.write(payload)


def not_found(handler):
    payload = json.dumps({"error": {"message": "Not found."}}).encode()
    handler.send_response(404)
    handler.send_header("Content-Type", "application/json")
    handler.send_header("Content-Length", str(len(payload)))
    handler.send_header("Connection", "close")
    handler.end_headers()
    handler.wfile.write(payload)


class Stub(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *args):
        pass

    def do_GET(self):
        if self.path.split("?")[0] in ("/models", "/v1/models"):
            body = {
                "object": "list",
                "data": [
                    {"id": MODEL_ID, "object": "model", "created": 0, "owned_by": "nod-test"}
                ],
            }
            payload = json.dumps(body).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(payload)
        else:
            not_found(self)

    def do_POST(self):
        if self.path.split("?")[0] not in ("/chat/completions", "/v1/chat/completions"):
            not_found(self)
            return
        length = int(self.headers.get("Content-Length") or 0)
        try:
            body = json.loads(self.rfile.read(length) or b"{}")
        except json.JSONDecodeError:
            body = {}
        reply = reply_for(body)
        print(json.dumps({"new": newest_text(body)[-400:], "reply": reply}), file=sys.stderr, flush=True)
        self.close_connection = True
        if reply is None:
            not_found(self)
        elif body.get("stream"):
            send_stream(self, reply)
        else:
            send_completion(self, reply)


def main():
    if len(sys.argv) != 2:
        print("usage: model_stub.py <model-stub.json>", file=sys.stderr)
        return 2
    with open(sys.argv[1], encoding="utf-8") as file:
        loaded = json.load(file)
    REPLIES.extend(loaded["replies"])
    server = ThreadingHTTPServer(("0.0.0.0", int(os.environ.get("PORT", "8000"))), Stub)
    server.serve_forever()


if __name__ == "__main__":
    sys.exit(main())
