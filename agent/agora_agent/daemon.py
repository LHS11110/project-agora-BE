import asyncio, base64, binascii, json, os, signal, stat
from pathlib import Path
from dotenv import load_dotenv
from .engine import run_turn
from .codex_engine import CodexUnavailable, PUBLIC_MODEL, codex_ready, codex_turn
from .settings import options
from .providers import LOCAL_MODEL, LOCAL_OLLAMA_URL
import anthropic
import httpx
from openai import APIStatusError, APIConnectionError, APITimeoutError

# Both SDKs raise their own classes; the user-facing mapping is the same.
STATUS_ERRORS = (APIStatusError, anthropic.APIStatusError)
TIMEOUT_ERRORS = (APITimeoutError, anthropic.APITimeoutError)
CONNECTION_ERRORS = (APIConnectionError, anthropic.APIConnectionError)

MAX_FRAME = 1_000_000
MAX_IMAGES = 4
# Leading bytes each accepted image type must start with.
IMAGE_TYPES = {"image/jpeg": b"\xff\xd8\xff", "image/png": b"\x89PNG\r\n\x1a\n", "image/webp": b"RIFF"}
CANVAS_CONSENT_VERSION = "agent-local-v3"


async def local_model_ready():
    if os.getenv("AGENT_LOCAL_ENABLED") != "1":
        return False
    try:
        async with httpx.AsyncClient(timeout=2, trust_env=False, follow_redirects=False) as client:
            response = await client.get(LOCAL_OLLAMA_URL + "/api/tags")
            response.raise_for_status()
            return any(entry["name"] == LOCAL_MODEL for entry in response.json()["models"])
    except (httpx.HTTPError, ValueError, TypeError, KeyError):
        return False


def codex_backend():
    """Demo switch: canvas 'local' turns run through the Codex CLI instead of Ollama."""
    return os.getenv("AGENT_LOCAL_BACKEND", "").strip().lower() == "codex"


def public_error(error):
    if isinstance(error, BaseExceptionGroup):
        return public_error(error.exceptions[0])
    if isinstance(error, CodexUnavailable):
        if str(error) == "AGENT_NOT_CONFIGURED":
            return {"error": "AGENT_NOT_CONFIGURED", "message": "서버에서 AI 에이전트를 사용할 수 없습니다."}
        return {"error": "AGENT_FAILED", "message": "AI 에이전트 요청에 실패했습니다. 잠시 후 다시 시도해주세요."}
    if isinstance(error, ValueError) and str(error) == "AGENT_API_KEY_INVALID":
        return {"error":"AGENT_API_KEY_INVALID","message":"이 연결에 허용된 개발자 API 키를 확인해주세요."}
    if isinstance(error, ValueError) and str(error) == "AGENT_OPTIONS_INVALID":
        return {"error":"AGENT_OPTIONS_INVALID","message":"에이전트 설정값이 허용 범위를 벗어났습니다."}
    if isinstance(error, ValueError) and str(error) == "AGENT_CONSENT_REQUIRED":
        return {"error":"AGENT_CONSENT_REQUIRED","message":"에이전트의 데이터 전송 조건에 동의한 뒤 다시 요청해주세요."}
    if isinstance(error, STATUS_ERRORS):
        if error.status_code == 429:
            return {
                "error": "AGENT_PROVIDER_BUSY",
                "message": "요청이 너무 많습니다. 잠시 후 다시 시도해주세요.",
            }
        if error.status_code in (401, 403):
            return {
                "error": "AGENT_PROVIDER_AUTH_FAILED",
                "message": "모델 제공 서비스 인증이 거부되었습니다. API 키와 모델 사용 권한을 확인해주세요.",
            }
        return {
            "error": "AGENT_PROVIDER_ERROR",
            "message": f"모델 제공 서비스가 오류를 반환했습니다. (HTTP {error.status_code}) 이미 반영된 변경은 유지됩니다.",
        }
    if isinstance(error, TIMEOUT_ERRORS):
        return {
            "error": "AGENT_PROVIDER_TIMEOUT",
            "message": "모델 제공 서비스 응답 시간이 초과되었습니다. 이미 반영된 변경은 유지됩니다.",
        }
    if isinstance(error, CONNECTION_ERRORS):
        return {
            "error": "AGENT_PROVIDER_UNAVAILABLE",
            "message": "모델 제공 서비스에 연결할 수 없습니다. 이미 반영된 변경은 유지됩니다.",
        }
    return {
        "error": "AGENT_FAILED",
        "message": "에이전트 요청에 실패했습니다. 모델 설정·API 키·제공 서비스의 상태를 확인해주세요. 이미 반영된 변경은 유지됩니다.",
    }


def turn_images(value):
    """Images the user attached to this turn, decoded; C++ already bounds them."""
    if value is None:
        return []
    if not isinstance(value, list) or len(value) > MAX_IMAGES:
        raise ValueError("AGENT_OPTIONS_INVALID")
    images = []
    for entry in value:
        if not isinstance(entry, dict) or set(entry) != {"name", "media_type", "data"}:
            raise ValueError("AGENT_OPTIONS_INVALID")
        name, media_type, data = entry["name"], entry["media_type"], entry["data"]
        if (not isinstance(name, str) or not 1 <= len(name) <= 160 or media_type not in IMAGE_TYPES
                or not isinstance(data, str) or not 1 <= len(data) <= 600_000):
            raise ValueError("AGENT_OPTIONS_INVALID")
        try:
            raw = base64.b64decode(data, validate=True)
        except (binascii.Error, ValueError):
            raise ValueError("AGENT_OPTIONS_INVALID") from None
        if not raw.startswith(IMAGE_TYPES[media_type]):
            raise ValueError("AGENT_OPTIONS_INVALID")
        images.append({"name": name, "media_type": media_type, "data": raw})
    return images


async def serve(reader, writer):
    async def send(value):
        encoded = (json.dumps(value, ensure_ascii=False) + "\n").encode()
        if len(encoded) > MAX_FRAME:
            raise ValueError("Frame too large")
        writer.write(encoded)
        await writer.drain()

    async def bridge(name, arguments):
        nonlocal sequence
        if name not in {"list_objects", "get_objects", "create_objects", "patch_objects"}:
            return {"error": "AGENT_TOOL_DENIED"}
        sequence += 1
        await send(
            {"type": "tool", "id": sequence, "name": name, "arguments": arguments}
        )
        line = await reader.readline()
        if not line:
            raise ConnectionError("C++ bridge closed")
        value = json.loads(line)
        if value.get("type") != "tool_result" or value.get("id") != sequence:
            raise ValueError("Bridge mismatch")
        return value.get("result", {})

    async def progress(text):
        await send({"type": "output", "output": text})

    sequence = 0
    try:
        payload = json.loads(await asyncio.wait_for(reader.readline(), 10))
        supplied_options = payload.get("options", {})
        if not isinstance(supplied_options, dict):
            raise ValueError("AGENT_OPTIONS_INVALID")
        if "api_key" in payload:
            raise ValueError("AGENT_API_KEY_INVALID")
        config = options({"provider": "local", **supplied_options})
        if config["provider"] != "local" or config["model"] not in ("", LOCAL_MODEL, "qwen2.5:1.5b"):
            raise ValueError("AGENT_OPTIONS_INVALID")
        if config["model"] == "qwen2.5:1.5b":
            config["model"] = LOCAL_MODEL
        config["max_steps"] = 4
        config["max_tokens"] = min(config["max_tokens"], 768)
        if payload.get("operation") == "status":
            await send({
                "defaults": config, "ready": True,
                "configured": codex_ready() if codex_backend() else await local_model_ready(),
                "credential_source": "none", "provider": "local",
                "model": PUBLIC_MODEL if codex_backend() else LOCAL_MODEL,
            })
            return
        if payload.get("operation") != "run":
            raise ValueError("AGENT_OPTIONS_INVALID")
        if payload.get("consent_version") != CANVAS_CONSENT_VERSION:
            raise ValueError("AGENT_CONSENT_REQUIRED")
        if (
            not isinstance(payload.get("message"), str)
            or not 1 <= len(payload["message"]) <= 8000
        ):
            raise ValueError("Invalid message")
        if not codex_backend() and not await local_model_ready():
            await send({"error": "AGENT_NOT_CONFIGURED", "message": "서버의 로컬 모델을 사용할 수 없습니다."})
            return
        images = turn_images(payload.get("images"))
        anchor = payload.get("anchor")
        if not isinstance(anchor, dict):
            anchor = {}
        anchor = {
            axis: value
            for axis in ("x", "y")
            if type(value := anchor.get(axis)) in (int, float) and -1e9 <= value <= 1e9
        }
        if semaphore.locked():
            await send(
                {
                    "error": "AGENT_BUSY",
                    "message": "다른 에이전트 요청을 처리 중입니다. 잠시 후 다시 시도해주세요.",
                }
            )
            return
        async with semaphore:
            limit = min(220, int(os.getenv("AGENT_TIMEOUT_SECONDS", "210")))
            async with asyncio.timeout(limit):
                turn = {
                    "message": payload["message"],
                    "anchor": anchor,
                    "options": config,
                    "selected_ids": payload.get("selected_ids", []),
                    "images": images,
                }
                if codex_backend():
                    # Leave room to report the timeout before the daemon's own deadline.
                    result = await codex_turn(turn, bridge, progress, timeout=max(30, limit - 10))
                else:
                    result = await run_turn(turn, bridge, progress)
                await send(result)
    except TimeoutError:
        try:
            await send(
                {
                    "error": "AGENT_TIMEOUT",
                    "message": "에이전트 제한 시간을 초과했습니다. 이미 반영된 변경은 유지됩니다.",
                }
            )
        except Exception:
            pass
    except Exception as error:
        # Provider exception strings can include request data; never return/log them.
        try:
            await send(public_error(error))
        except Exception:
            pass
    finally:
        writer.close()
        try:
            await writer.wait_closed()
        except Exception:
            pass


async def main():
    global semaphore
    load_dotenv(Path(__file__).resolve().parents[1] / ".env")
    semaphore = asyncio.Semaphore(
        max(1, min(4, int(os.getenv("AGENT_MAX_CONCURRENT", "2"))))
    )
    path = Path(os.getenv("AGENT_SOCKET", "/run/agora-agent/agent.sock"))
    path.parent.mkdir(parents=True, exist_ok=True)
    if path.exists():
        if not stat.S_ISSOCK(path.lstat().st_mode):
            raise RuntimeError("Refusing to replace non-socket path")
        path.unlink()
    os.umask(0o007)
    server = await asyncio.start_unix_server(serve, str(path), limit=MAX_FRAME)
    os.chmod(path, 0o660)
    stop = asyncio.Event()
    for sig in (signal.SIGTERM, signal.SIGINT):
        asyncio.get_running_loop().add_signal_handler(sig, stop.set)
    async with server:
        await stop.wait()
    path.unlink(missing_ok=True)


if __name__ == "__main__":
    asyncio.run(main())
