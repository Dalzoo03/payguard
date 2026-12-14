#!/usr/bin/env python3
"""PayGuard 실험용 독립 HTTP 모의 은행. Python3 표준 라이브러리만 사용한다.

- POST /transfers               송금 요청. externalReferenceId 기준 멱등(재요청은 기존 결과, executionCount 불변)
- GET  /transfers/succeeded     성공한 송금 목록
- GET  /transfers/{refId}       결과 조회 (SUCCESS 또는 NOT_FOUND) + executionCount
- POST /admin/config            {"responseDelayMs": 3000} 응답 지연 설정
- GET  /health                  200 OK

신규 송금은 먼저 SUCCESS로 기록한 뒤 responseDelayMs만큼 기다렸다 응답한다.
응답을 기다리는 동안 호출자(PayGuard)가 강제 종료되는 상황을 재현하기 위함이다. 기록은 메모리에만 둔다.
"""
import argparse
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

lock = threading.Lock()
transfers = {}  # externalReferenceId -> dict
config = {"responseDelayMs": 0}


class Handler(BaseHTTPRequestHandler):
    def _send(self, code, body):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError):
            pass  # 호출자가 응답 전에 죽은 경우

    def _read_json(self):
        if "chunked" in (self.headers.get("Transfer-Encoding") or "").lower():
            raw = b""
            while True:
                size = int(self.rfile.readline().split(b";")[0].strip() or b"0", 16)
                if size == 0:
                    self.rfile.readline()
                    break
                raw += self.rfile.read(size)
                self.rfile.readline()
        else:
            raw = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        try:
            return json.loads(raw or b"{}")
        except json.JSONDecodeError:
            return None

    def do_GET(self):
        if self.path == "/health":
            return self._send(200, {"status": "UP"})
        if self.path == "/transfers/succeeded":
            with lock:
                items = [dict(t) for t in transfers.values() if t["status"] == "SUCCESS"]
            return self._send(200, {"transfers": items})
        if self.path.startswith("/transfers/"):
            ref = self.path[len("/transfers/"):]
            with lock:
                t = transfers.get(ref)
                body = dict(t) if t else {"externalReferenceId": ref, "status": "NOT_FOUND", "executionCount": 0}
            return self._send(200, body)
        self._send(404, {"error": "not found"})

    def do_POST(self):
        body = self._read_json()
        if body is None:
            return self._send(400, {"error": "invalid json"})
        if self.path == "/admin/config":
            delay = body.get("responseDelayMs")
            if not isinstance(delay, int) or delay < 0:
                return self._send(400, {"error": "responseDelayMs must be a non-negative integer"})
            with lock:
                config["responseDelayMs"] = delay
            return self._send(200, dict(config))
        if self.path == "/transfers":
            ref = body.get("externalReferenceId")
            amount = body.get("amount")
            if not isinstance(ref, str) or not ref or not isinstance(amount, int) or amount <= 0:
                return self._send(400, {"error": "externalReferenceId and positive integer amount required"})
            with lock:
                existing = transfers.get(ref)
                result = dict(existing) if existing else None
                if result is None:
                    t = {"externalReferenceId": ref, "status": "SUCCESS", "executionCount": 1,
                         "toBankCode": body.get("toBankCode"), "amount": amount}
                    transfers[ref] = t
                    delay = config["responseDelayMs"]
            if existing:
                # 중복 요청: 응답 전송은 Lock 밖에서 한다(느린 클라이언트가 다른 요청을 막지 않도록).
                return self._send(200, result)
            result = dict(t)
            print(f"[mock-bank] executed {ref} amount={amount}; responding in {delay}ms", flush=True)
            time.sleep(delay / 1000)
            return self._send(200, result)
        self._send(404, {"error": "not found"})

    def log_message(self, fmt, *args):
        pass


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--port", type=int, default=9090)
    parser.add_argument("--delay-ms", type=int, default=0)
    args = parser.parse_args()
    config["responseDelayMs"] = args.delay_ms
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    print(f"[mock-bank] listening on 127.0.0.1:{args.port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
