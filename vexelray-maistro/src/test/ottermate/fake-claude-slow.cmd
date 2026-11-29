@rem A stand-in for claude.exe whose turn takes eight seconds (replay-slow-turn.jsonl, a #sleep line before the reply),
@rem so detach-close.txt can close the window mid-turn. See FakeClaude.java. Asked `auth status`, it is signed in.
@if "%1"=="auth" (
  echo {"loggedIn": true, "authMethod": "fake"}
  exit /b 0
)
@java "%~dp0FakeClaude.java" "%~dp0replay-slow-turn.jsonl" "%~dp0..\..\..\target\fake-claude-stdin.txt"
