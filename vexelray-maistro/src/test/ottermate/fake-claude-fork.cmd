@rem A stand-in for claude.exe whose every turn says a decision, and which, run as the fork that keeps the session's
@rem data current ("background copy"), asks for Bash (to be refused), then notes the decision with change_data and
@rem ends with a cost. See FakeClaude.java. Asked `auth status`, it is signed in.
@if "%1"=="auth" (
  echo {"loggedIn": true, "authMethod": "fake"}
  exit /b 0
)
@java "%~dp0FakeClaude.java" "%~dp0replay-fork-turn.jsonl" "%~dp0..\..\..\target\fake-claude-stdin.txt"
