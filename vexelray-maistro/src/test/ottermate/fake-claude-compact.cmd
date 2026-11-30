@rem A stand-in for claude.exe that compacts its conversation when sent "/compact", as Claude Code 2.1.330 does
@rem (src/test/resources/agent/real-compact.jsonl), and otherwise answers with a short turn. Keeps what it is sent in
@rem target/fake-claude-stdin.txt. See FakeClaude.java. Asked `auth status`, it is signed in.
@if "%1"=="auth" (
  echo {"loggedIn": true, "authMethod": "fake"}
  exit /b 0
)
@java "%~dp0FakeClaude.java" "%~dp0replay-compact-turn.jsonl" "%~dp0..\..\..\target\fake-claude-stdin.txt"
