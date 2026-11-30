@rem A stand-in for claude.exe whose turns end as Claude Code's do, with what the process has spent since it
@rem started: $0.01 after a first message, $0.03 after one containing "again". Keeps what it is sent in
@rem target/fake-claude-stdin.txt. See FakeClaude.java. Asked `auth status`, it is signed in.
@if "%1"=="auth" (
  echo {"loggedIn": true, "authMethod": "fake"}
  exit /b 0
)
@java "%~dp0FakeClaude.java" "%~dp0replay-cost-turn.jsonl" "%~dp0..\..\..\target\fake-claude-stdin.txt"
