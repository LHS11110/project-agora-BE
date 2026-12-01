import json, os, stat, sys
from pathlib import Path
import pytest
from agora_agent import codex_engine, daemon
from agora_agent.codex_engine import CodexUnavailable, codex_command, codex_env, codex_turn, parse_event

FAKE = Path(__file__).with_name("fake_codex.py")


@pytest.fixture
def fake_codex(tmp_path, monkeypatch):
    home = tmp_path / "codex-home"
    home.mkdir()
    (home / "auth.json").write_text("{}")
    binary = tmp_path / "codex"
    # Codex runs with a filtered environment, so test controls travel through the wrapper.
    binary.write_text(f"#!/bin/sh\nexport FAKE_CODEX_MODE=\"$(cat {tmp_path}/mode 2>/dev/null || echo ok)\"\n"
                      f"export FAKE_CODEX_ENV_DUMP={tmp_path}/env.json\nexec {sys.executable} {FAKE} \"$@\"\n")
    binary.chmod(binary.stat().st_mode | stat.S_IEXEC)
    monkeypatch.setenv("AGENT_CODEX_HOME", str(home))
    monkeypatch.setenv("AGENT_CODEX_BIN", str(binary))
    return tmp_path


def recorder():
    calls = []

    async def bridge(name, arguments):
        calls.append((name, arguments))
        return {"object_ids": ["note-1"]} if name == "create_objects" else {"objects": []}

    async def progress(text):
        calls.append(("progress", text))

    return calls, bridge, progress


def test_command_disables_codex_tools_and_keeps_canvas_mcp(tmp_path, monkeypatch):
    monkeypatch.setenv("AGENT_CODEX_BIN", sys.executable)
    command = codex_command(tmp_path, tmp_path / "mcp.sock", "max")
    joined = " ".join(command)
    for feature in ("shell_tool", "unified_exec", "view_image", "image_generation", "apps", "plugins",
                    "browser_use", "computer_use", "hooks", "multi_agent", "collaboration_modes"):
        assert f"--disable {feature}" in joined
    assert "-s read-only" in joined and 'approval_policy="never"' in joined and 'web_search="disabled"' in joined
    assert "--ignore-user-config" in joined and "--ephemeral" in joined
    assert 'model_reasoning_effort="high"' in joined
    assert command[-1] == "-"  # The prompt is sent on stdin, never on the command line.


def test_codex_gets_no_service_secrets(monkeypatch, tmp_path):
    monkeypatch.setenv("AGENT_CODEX_HOME", str(tmp_path))
    monkeypatch.setenv("AGENT_ANTHROPIC_API_KEY", "secret-anthropic")
    monkeypatch.setenv("AGENT_API_KEY", "secret-legacy")
    env = codex_env()
    assert env["CODEX_HOME"] == str(tmp_path) and env["HOME"] == str(tmp_path)
    assert not any("secret" in value for value in env.values())


def test_events_drive_progress_and_answer():
    state = {"answer": "", "failed": False, "completed": False}
    assert parse_event('{"type":"item.started","item":{"type":"mcp_tool_call","server":"canvas","tool":"get_objects"}}', state) == "도구 실행: get_objects\n"
    # Codex's own bookkeeping tools are not shown as canvas work.
    assert parse_event('{"type":"item.started","item":{"type":"mcp_tool_call","server":"codex","tool":"list_mcp_resources"}}', state) is None
    parse_event('{"type":"item.completed","item":{"type":"error","message":"warning"}}', state)
    parse_event('{"type":"item.completed","item":{"type":"agent_message","text":"done"}}', state)
    parse_event('{"type":"turn.completed"}', state)
    parse_event("not json", state)
    assert state == {"answer": "done", "failed": False, "completed": True}


@pytest.mark.asyncio
async def test_turn_reaches_canvas_tools_through_the_stdio_proxy(fake_codex, monkeypatch):
    dump = fake_codex / "env.json"
    monkeypatch.setenv("AGENT_ANTHROPIC_API_KEY", "secret-anthropic")
    calls, bridge, progress = recorder()
    result = await codex_turn({"message": "메모를 만들어줘", "anchor": {"x": .5, "y": .5}, "selected_ids": ["a"],
                               "options": {"reasoning_effort": "low"}}, bridge, progress, timeout=60)
    assert result["object_ids"] == ["note-1"] and result["model"] == "ai-agent"
    # Delete is never offered to Codex.
    assert result["answer"].startswith("tools=create_objects,get_objects,list_objects,patch_objects ")
    assert ("create_objects", {"items": [{"kind": "note", "text": "hello", "x": .5, "y": .5}]}) in calls
    assert ("progress", "도구 실행: create_objects\n") in calls
    seen = json.loads(dump.read_text())
    assert "secret-anthropic" not in json.dumps(seen["env"])
    assert '"selected_ids": ["a"]' in seen["stdin"] and "메모를 만들어줘" in seen["stdin"]
    assert "메모를 만들어줘" not in " ".join(seen["args"])


@pytest.mark.asyncio
async def test_failed_turn_is_an_error_but_partial_changes_are_reported(fake_codex, monkeypatch):
    calls, bridge, progress = recorder()
    (fake_codex / "mode").write_text("fail")
    with pytest.raises(CodexUnavailable):
        await codex_turn({"message": "x"}, bridge, progress, timeout=30)
    (fake_codex / "mode").write_text("partial")
    result = await codex_turn({"message": "x"}, bridge, progress, timeout=60)
    assert result["object_ids"] == ["note-1"] and result["limited"] is True


@pytest.mark.asyncio
async def test_missing_login_is_not_configured(tmp_path, monkeypatch):
    monkeypatch.setenv("AGENT_CODEX_HOME", str(tmp_path))
    monkeypatch.setenv("AGENT_CODEX_BIN", sys.executable)
    _, bridge, progress = recorder()
    with pytest.raises(CodexUnavailable) as error:
        await codex_turn({"message": "x"}, bridge, progress)
    assert daemon.public_error(error.value)["error"] == "AGENT_NOT_CONFIGURED"


def test_backend_switch_is_explicit(monkeypatch):
    monkeypatch.delenv("AGENT_LOCAL_BACKEND", raising=False)
    assert daemon.codex_backend() is False
    monkeypatch.setenv("AGENT_LOCAL_BACKEND", "codex")
    assert daemon.codex_backend() is True


@pytest.mark.asyncio
async def test_attached_images_reach_codex_as_files(fake_codex):
    dump = fake_codex / "env.json"
    calls, bridge, progress = recorder()
    jpeg = b"\xff\xd8\xff\xe0fake-jpeg"
    await codex_turn({"message": "이 그림을 설명해줘", "options": {}, "selected_ids": [],
                      "images": [{"name": "chart.jpg", "media_type": "image/jpeg", "data": jpeg}]},
                     bridge, progress, timeout=60)
    seen = json.loads(dump.read_text())
    assert seen["images"] == [jpeg.hex()]
    assert seen["args"][-1] == "-" and sum(arg.startswith("--image=") for arg in seen["args"]) == 1
    assert "이미지 1개" in seen["stdin"] and '"chart.jpg"' in seen["stdin"]


def test_daemon_decodes_only_bounded_real_images():
    import base64
    png = b"\x89PNG\r\n\x1a\n" + b"0" * 16
    good = {"name": "a.png", "media_type": "image/png", "data": base64.b64encode(png).decode()}
    assert daemon.turn_images(None) == []
    assert daemon.turn_images([good]) == [{"name": "a.png", "media_type": "image/png", "data": png}]
    for invalid in ([good] * 5, "x", [{**good, "media_type": "image/svg+xml"}], [{**good, "data": "not base64!"}],
                    [{**good, "media_type": "image/jpeg"}], [{**good, "extra": 1}], [{**good, "name": ""}]):
        with pytest.raises(ValueError):
            daemon.turn_images(invalid)
