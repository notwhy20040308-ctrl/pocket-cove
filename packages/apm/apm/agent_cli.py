"""Standalone AgentBus CLI entrypoint (`python -m apm.agent_cli`)."""

import sys

from .api.agent_cli import main

if __name__ == "__main__":
    raise SystemExit(main())
