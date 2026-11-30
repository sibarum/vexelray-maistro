@rem A stand-in for claude.exe whose turn adds an asset through maistro-session (asking first), and, asked to
@rem "work in src/main", asks to run Bash offering "Allow working in src/main". See FakeClaude.java.
@rem Asked `auth status`, it is signed in.
@if "%1"=="auth" (
  echo {"loggedIn": true, "authMethod": "fake"}
  exit /b 0
)
@java "%~dp0FakeClaude.java" "%~dp0replay-asset-turn.jsonl" "%~dp0..\..\..\target\fake-claude-stdin.txt"
