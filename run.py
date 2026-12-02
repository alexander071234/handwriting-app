"""Launch script for Handwriting Assignment Studio."""

import socket
import uvicorn


def _get_lan_ip() -> str:
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"


if __name__ == "__main__":
    lan_ip = _get_lan_ip()
    print(f"\n[HandwritingApp] PC 접속: http://127.0.0.1:8000")
    print(f"[HandwritingApp] 패드/태블릿(같은 Wi-Fi) 접속: http://{lan_ip}:8000\n")
    uvicorn.run("backend.main:app", host="0.0.0.0", port=8000, reload=True)
