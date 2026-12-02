"""測試用假 AI 伺服器（OpenAI 相容格式）。每次回一句不重複的回覆，延遲 0.5～2.5 秒模擬真實 AI。"""
import itertools
import json
import random
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

counter = itertools.count(1)


class H(BaseHTTPRequestHandler):
    def do_POST(self):
        n = int(self.headers.get("Content-Length", 0))
        body = json.loads(self.rfile.read(n) or b"{}")
        msgs = body.get("messages", [])
        incoming = msgs[-1]["content"] if msgs else ""
        time.sleep(random.uniform(0.5, 2.5))
        reply = f"您好～收到，請問地址在哪裡呢？#{next(counter)}"
        print(f"AI  in={incoming[-40:]!r}  out={reply!r}", flush=True)
        out = json.dumps({"choices": [{"message": {"role": "assistant", "content": reply}}]}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(out)))
        self.end_headers()
        self.wfile.write(out)

    def log_message(self, *a):
        pass


ThreadingHTTPServer(("0.0.0.0", 8080), H).serve_forever()
