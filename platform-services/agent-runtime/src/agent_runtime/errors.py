"""Errors the REST API turns into application/problem+json and the UI into a message (no Flask here)."""
from __future__ import annotations


class ApiError(Exception):
    def __init__(self, status: int, code: str, message: str, violations: list | None = None):
        super().__init__(message)
        self.status = status
        self.code = code
        self.violations = violations or []


class NotFound(ApiError):
    def __init__(self, message: str, code: str = "NOT_FOUND"):
        super().__init__(404, code, message)
