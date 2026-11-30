@rem A stand-in for claude.exe whose turn, asked to "tick it off", changes the session's data through maistro-session
@rem (change_data), and otherwise says "Noted.". See FakeClaude.java. Asked `auth status`, it is signed in.
@if "%1"=="auth" (
  echo {"loggedIn": true, "authMethod": "fake"}
  exit /b 0
)
@java "%~dp0FakeClaude.java" "%~dp0replay-data-turn.jsonl" "%~dp0..\..\..\target\fake-claude-stdin.txt"
