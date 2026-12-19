# Stockfish bridge

A small local HTTP bridge in front of a Stockfish binary, used by the
ChessOverlay Android app to analyze a chess position read from a post-game
review/analysis board. It does not fetch anything from the internet and does
not act on a live game by itself — it only answers "given this FEN, what does
Stockfish think?".

## Setup

1. Install Stockfish itself (not included here). On Debian/Ubuntu:
   ```
   sudo apt install stockfish
   ```
   Then find the binary path (commonly `/usr/games/stockfish` or
   `/usr/bin/stockfish`):
   ```
   which stockfish
   ```
   Edit `STOCKFISH_PATH` at the top of `stockfish_bridge.py` to match.

2. Install Python dependencies:
   ```
   pip install -r requirements.txt
   ```

3. Run the server:
   ```
   uvicorn stockfish_bridge:app --host 0.0.0.0 --port 8080
   ```
   `--host 0.0.0.0` lets your phone reach this bridge over Wi-Fi using this
   computer's LAN IP (e.g. `http://192.168.1.5:8080/uci`). If you only ever
   run this bridge on the phone itself (e.g. under Termux), you can bind to
   `127.0.0.1` instead and use that same address in the app.

4. In the ChessOverlay app's "Alamat Stockfish bridge" field, enter:
   ```
   http://<this computer's LAN IP>:8080/uci
   ```

## Health check

```
curl http://127.0.0.1:8080/health
```
Returns `{"status": "ok"}` once the engine has started successfully, or a 503
with a `detail` message explaining what went wrong (e.g. a bad
`STOCKFISH_PATH`).
