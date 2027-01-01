"""在 macOS / Linux 执行 python3 src/test/scripts/cli-approval-pty.py，需先 mvn package。"""
import fcntl
import json
import os
import pty
import select
import signal
import struct
import tempfile
import termios
import threading
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path


JAR = Path(__file__).resolve().parents[3] / "target/codly-1.0-SNAPSHOT.jar"
PROMPT = "批准？[y/a/N] > "


class Model(BaseHTTPRequestHandler):
    def do_POST(self):
        request = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        stream = request.get("stream")
        reply = {"content": "done-pty"}
        if stream and not any("tool_call_id" in m for m in request["messages"]):
            calls = [
                ("read_file", {"filePath": "demo.txt"}),
                ("edit_file", {"filePath": "demo.txt", "oldText": "old", "newText": "new"}),
                ("Bash", {"command": "printf demo > result.txt"}),
            ]
            reply = {"tool_calls": [
                {"index": i, "id": "call" + str(i), "type": "function",
                 "function": {"name": name, "arguments": json.dumps(args)}}
                for i, (name, args) in enumerate(calls)
            ]}
        data = json.dumps({"choices": [{"delta" if stream else "message": reply}]})
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream" if stream else "application/json")
        self.end_headers()
        self.wfile.write(("data: " + data + "\n\ndata: [DONE]\n\n" if stream else data).encode())


def wait_for(fd, text):
    deadline = time.monotonic() + 10
    output = bytearray()
    while text.encode() not in output:
        if not select.select([fd], [], [], max(0, deadline - time.monotonic()))[0]:
            raise AssertionError(f"未看到 {text!r}，终端末尾 {output.decode(errors='replace')[-500:]!r}")
        chunk = os.read(fd, 8192)
        if not chunk:
            raise AssertionError("CLI 提前退出")
        output.extend(chunk)
    return output.decode(errors="replace")


def check(root, server):
    home = root / ".codly"
    home.mkdir()
    (home / "settings.json").write_text(json.dumps({
        "provider": "qwen", "defaultModel": "test", "apiKey": "test",
        "apiUrl": f"http://127.0.0.1:{server.server_port}/chat",
    }))
    project = root / "project"
    project.mkdir()
    file = project / "demo.txt"
    file.write_text("old")
    pid, fd = pty.fork()
    if pid == 0:
        os.chdir(project)
        os.environ.update(HOME=str(root), TERM="xterm-256color")
        fcntl.ioctl(0, termios.TIOCSWINSZ, struct.pack("HHHH", 20, 48, 0, 0))
        os.execlp("java", "java", "-Dfile.encoding=UTF-8", f"-Duser.home={root}", "-jar", str(JAR))
    worker = threading.Thread(target=server.serve_forever, daemon=True)
    worker.start()
    try:
        start = wait_for(fd, "> ")
        assert "Codly" in start and "/help" in start and "请求批准" in start
        assert "██" not in start and "上下文估算" not in start
        os.write(fd, b"edit\r")
        # 提交后，看到完整审批提示前不发送任何按键。旧实现会停在第一个只读工具的 peek。
        output = wait_for(fd, PROMPT)
        assert all(t in output for t in ["读取文件", "【等待批准】", "-old", "+new", "可记忆范围"])
        assert file.read_text() == "old"
        os.write(fd, b"y\r")
        assert "printf demo" in wait_for(fd, PROMPT)
        assert file.read_text() == "new"
        os.write(fd, b"\r")
        end = wait_for(fd, "done-pty")
        assert "用户拒绝" in end and "读取文件 · 编辑文件 · /trace" in end
        assert not (project / "result.txt").exists()
        print("通过：只读工具无等待，写入前可见审批，允许单次修改，回车拒绝 Bash")
    finally:
        if not os.waitpid(pid, os.WNOHANG)[0]:
            os.kill(pid, signal.SIGTERM)
            os.waitpid(pid, 0)
        os.close(fd)
        server.shutdown()
        worker.join()


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp, HTTPServer(("127.0.0.1", 0), Model) as http:
        check(Path(tmp), http)
