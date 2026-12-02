"""Test-only reranker for the platform's CUSTOM_HTTP reranker wire contract.
POST / {"query": str, "documents": [str], "model": str|null} -> {"scores": [float]}
Score = fraction of query content words found in the document (lexical overlap), so it
deliberately disagrees with vector order sometimes."""
import json, re
from http.server import BaseHTTPRequestHandler, HTTPServer
STOP = set("a an the is are do does did i my me you your to of for in on and or it can how what when where why will be".split())
def words(s): return [w for w in re.findall(r"[a-z0-9]+", s.lower()) if w not in STOP]
class H(BaseHTTPRequestHandler):
    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
        q = set(words(body.get("query", "")))
        scores = []
        for d in body.get("documents", []):
            dw = set(words(d)); scores.append(round(len(q & dw) / max(1, len(q)), 4))
        out = json.dumps({"scores": scores}).encode()
        self.send_response(200); self.send_header("Content-Type", "application/json"); self.send_header("Content-Length", str(len(out))); self.end_headers(); self.wfile.write(out)
    def log_message(self, *a): print("rerank", self.path, *a, flush=True)
HTTPServer(("0.0.0.0", 28991), H).serve_forever()
