"""
stockfish_bridge.py — a small HTTP bridge in front of a local Stockfish (UCI)
binary, used by the ChessOverlay Android app to analyze a position that was
read off a post-game review/analysis board.

Requirements: pip install -r requirements.txt
Run:          uvicorn stockfish_bridge:app --host 0.0.0.0 --port 8080

Notes:
- Binding to 0.0.0.0 (not 127.0.0.1) lets a phone on the same Wi-Fi network
  reach this bridge via this computer's LAN IP. If the bridge runs ON the
  phone itself (e.g. under Termux), 127.0.0.1 in the app is fine instead.
- This bridge intentionally only accepts an already-built FEN and returns
  engine lines; it does not read anyone else's live game, pull data from a
  website, or act on a board automatically. What the phone app sends it is
  entirely up to the person running that app.
"""
import atexit
import logging
import queue
import shlex
import subprocess
import threading
import time
from typing import Optional

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("stockfish_bridge")

# Adjust this to wherever your Stockfish binary actually lives, e.g.:
#   Linux/macOS desktop: "/usr/local/bin/stockfish" or "/usr/games/stockfish"
#   Termux on Android:   "/data/data/com.termux/files/usr/bin/stockfish"
STOCKFISH_PATH = "/usr/games/stockfish"

ENGINE_START_TIMEOUT_S = 10
MOVE_WAIT_TIMEOUT_S = 60  # generous upper bound per analysis request


class AnalyzeReq(BaseModel):
    fen: str
    depth: int = Field(default=18, ge=1, le=40)
    multipv: int = Field(default=3, ge=1, le=8)


class EngineError(RuntimeError):
    pass


class Engine:
    """Owns one Stockfish subprocess and serializes access to it."""

    def __init__(self, path: str):
        try:
            self.proc = subprocess.Popen(
                shlex.split(path),
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT,
                text=True,
                bufsize=1,
            )
        except FileNotFoundError as e:
            raise EngineError(
                f"Could not start Stockfish at '{path}'. Check STOCKFISH_PATH "
                f"in stockfish_bridge.py points at a real, executable binary."
            ) from e

        self.lock = threading.Lock()
        self.queue: "queue.Queue[str]" = queue.Queue()
        self._alive = True
        threading.Thread(target=self._reader_loop, daemon=True).start()

        self._send("uci")
        self._wait_for("uciok", timeout=ENGINE_START_TIMEOUT_S)
        self._send("isready")
        self._wait_for("readyok", timeout=ENGINE_START_TIMEOUT_S)
        log.info("Stockfish engine ready (%s)", path)

    def _reader_loop(self):
        try:
            if self.proc.stdout is not None:
                for line in self.proc.stdout:
                    self.queue.put(line.rstrip("\n"))
        finally:
            self._alive = False
            # Unblock any waiter stuck on queue.get() once the process is gone.
            self.queue.put("__engine_process_exited__")

    def _send(self, cmd: str):
        if not self._alive or self.proc.stdin is None:
            raise EngineError("Stockfish process is not running.")
        self.proc.stdin.write(cmd + "\n")
        self.proc.stdin.flush()

    def _wait_for(self, token: str, timeout: float) -> str:
        deadline = time.monotonic() + timeout
        while True:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                raise EngineError(f"Timed out waiting for '{token}' from engine.")
            try:
                line = self.queue.get(timeout=remaining)
            except queue.Empty:
                raise EngineError(f"Timed out waiting for '{token}' from engine.")
            if line == "__engine_process_exited__":
                raise EngineError("Stockfish process exited unexpectedly.")
            if token in line:
                return line

    def analyze(self, fen: str, depth: int, multipv: int) -> list[dict]:
        with self.lock:
            if not self._alive:
                raise EngineError("Stockfish process is not running.")

            self._send(f"setoption name MultiPV value {multipv}")
            self._send("ucinewgame")
            self._send(f"position fen {fen}")
            self._send(f"go depth {depth}")

            lines: dict[int, dict] = {}
            best: Optional[str] = None
            deadline = time.monotonic() + MOVE_WAIT_TIMEOUT_S

            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise EngineError(
                        f"Engine did not finish within {MOVE_WAIT_TIMEOUT_S}s "
                        f"(depth={depth} may be too high, or the engine is stuck)."
                    )
                try:
                    line = self.queue.get(timeout=remaining)
                except queue.Empty:
                    raise EngineError("Timed out waiting for engine output.")

                if line == "__engine_process_exited__":
                    raise EngineError("Stockfish process exited unexpectedly.")

                if line.startswith("bestmove"):
                    parts = line.split()
                    best = parts[1] if len(parts) > 1 else None
                    break

                parsed = _parse_info_line(line)
                if parsed is not None:
                    idx, move = parsed
                    lines[idx] = move

            ordered = [lines[k] for k in sorted(lines.keys())]
            if not ordered and best:
                ordered = [{"uci": best, "score_cp": 0, "mate_in": None, "pv": [best]}]
            return ordered

    def shutdown(self):
        self._alive = False
        try:
            if self.proc.stdin is not None:
                self._send("quit")
        except Exception:
            pass
        try:
            self.proc.wait(timeout=3)
        except Exception:
            self.proc.kill()


def _parse_info_line(line: str) -> Optional[tuple[int, dict]]:
    """
    Parses one UCI 'info ...' line by tokens rather than a single monolithic
    regex, since real engines interleave extra fields (upperbound/lowerbound,
    wdl, hashfull, nps, tbhits, ...) between score and pv in ways a rigid
    regex can silently mis-capture. Returns (multipv_index, move_dict) or
    None if this line doesn't carry a usable score/pv.
    """
    if not line.startswith("info"):
        return None
    tokens = line.split()

    def find_value(key: str) -> Optional[str]:
        try:
            i = tokens.index(key)
            return tokens[i + 1]
        except (ValueError, IndexError):
            return None

    multipv_str = find_value("multipv")
    multipv_idx = int(multipv_str) if multipv_str and multipv_str.isdigit() else 1

    score_cp: Optional[int] = None
    mate_in: Optional[int] = None
    if "score" in tokens:
        score_pos = tokens.index("score")
        kind = tokens[score_pos + 1] if score_pos + 1 < len(tokens) else None
        value = tokens[score_pos + 2] if score_pos + 2 < len(tokens) else None
        if kind == "cp" and value is not None:
            score_cp = int(value)
        elif kind == "mate" and value is not None:
            mate_in = int(value)

    pv_list: list[str] = []
    if "pv" in tokens:
        pv_pos = tokens.index("pv")
        pv_list = tokens[pv_pos + 1:]

    if not pv_list or (score_cp is None and mate_in is None):
        return None

    return multipv_idx, {
        "uci": pv_list[0],
        "score_cp": score_cp,
        "mate_in": mate_in,
        "pv": pv_list,
    }


app = FastAPI(title="ChessOverlay Stockfish Bridge")
engine: Optional[Engine] = None
engine_init_error: Optional[str] = None

try:
    engine = Engine(STOCKFISH_PATH)
except EngineError as e:
    # Don't crash the whole process on import: let the server come up so
    # /health can report the problem clearly instead of uvicorn just dying
    # with a traceback the app can't see.
    engine_init_error = str(e)
    log.error("Engine failed to start: %s", engine_init_error)


@atexit.register
def _cleanup():
    if engine is not None:
        engine.shutdown()


@app.get("/health")
def health():
    if engine is None:
        raise HTTPException(status_code=503, detail=engine_init_error or "Engine not initialized")
    return {"status": "ok"}


@app.post("/uci")
def uci(req: AnalyzeReq):
    if engine is None:
        raise HTTPException(
            status_code=503,
            detail=f"Engine not available: {engine_init_error or 'unknown error'}",
        )
    try:
        lines = engine.analyze(req.fen, req.depth, req.multipv)
        return {"lines": lines}
    except EngineError as e:
        raise HTTPException(status_code=500, detail=str(e))
    except Exception as e:
        log.exception("Unexpected error during analysis")
        raise HTTPException(status_code=500, detail=f"Unexpected error: {e}")
