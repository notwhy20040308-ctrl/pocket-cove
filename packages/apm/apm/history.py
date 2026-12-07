"""Backward-compatible shim for the history store."""

from .api.config import fetch_local_http
from .storage.history_store import HISTORY_SCHEMA, History as _BaseHistory, observation_time, older_observation, select


class History(_BaseHistory):
    def __init__(self, root, initialize=False, **kwargs):
        kwargs.setdefault("http_fetcher", fetch_local_http)
        super().__init__(root, initialize=initialize, **kwargs)


__all__ = ["HISTORY_SCHEMA", "History", "observation_time", "older_observation", "select"]
