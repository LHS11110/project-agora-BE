#!/usr/bin/env python3
"""Stand-in for `codex exec --json` used by tests.

It starts the canvas MCP server exactly as configured on its command line (through the
real stdio proxy), creates one note, and prints Codex-style JSONL events. FAKE_CODEX_MODE
selects failure modes; FAKE_CODEX_ENV_DUMP records the environment it received.
"""
import asyncio, json, os, sys
from mcp import ClientSession, StdioServerParameters
from mcp.client.stdio import stdio_client


def option(args, key):
    for index, value in enumerate(args):
        if value == "-c" and args[index + 1].startswith(key + "="):
            return args[index + 1].split("=", 1)[1]
    raise SystemExit(f"missing {key}")


def emit(event):
    print(json.dumps(event), flush=True)


async def main(args):
    if dump := os.getenv("FAKE_CODEX_ENV_DUMP"):
        with open(dump, "w") as handle:
            images = [open(arg.split("=", 1)[1], "rb").read().hex() for arg in args if arg.startswith("--image=")]
            json.dump({"env": dict(os.environ), "args": args, "stdin": sys.stdin.read(), "images": images}, handle)
    mode = os.getenv("FAKE_CODEX_MODE", "ok")
    emit({"type": "thread.started"})
    emit({"type": "turn.started"})
    if mode == "fail":
        emit({"type": "turn.failed", "error": {"message": "boom"}})
        return 1
    command = json.loads(option(args, "mcp_servers.canvas.command"))
    proxy_args = json.loads(option(args, "mcp_servers.canvas.args"))
    env_line = option(args, "mcp_servers.canvas.env")
    pythonpath = env_line.split("=", 1)[1].strip(" {}")
    params = StdioServerParameters(command=command, args=proxy_args, env={"PYTHONPATH": json.loads(pythonpath)})
    async with stdio_client(params) as (read, write):
        async with ClientSession(read, write) as session:
            await session.initialize()
            names = sorted(tool.name for tool in (await session.list_tools()).tools)
            emit({"type": "item.started", "item": {"type": "mcp_tool_call", "server": "canvas", "tool": "create_objects"}})
            result = await session.call_tool("create_objects", {"items": [{"kind": "note", "text": "hello", "x": .5, "y": .5}]})
            emit({"type": "item.completed", "item": {"type": "mcp_tool_call", "server": "canvas", "tool": "create_objects"}})
    if mode == "partial":
        emit({"type": "turn.failed", "error": {"message": "stopped"}})
        return 1
    emit({"type": "item.completed", "item": {"type": "error", "message": "Codex is ignoring 1 unrecognized configuration setting."}})
    emit({"type": "item.completed", "item": {"type": "agent_message", "text": "tools=" + ",".join(names) + " result=" + result.content[0].text}})
    emit({"type": "turn.completed", "usage": {}})
    return 0


if __name__ == "__main__":
    sys.exit(asyncio.run(main(sys.argv[1:])))
