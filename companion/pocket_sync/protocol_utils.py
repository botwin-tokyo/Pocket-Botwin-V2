"""Stateless JSON/error helpers shared by optional Pocket protocol modules."""
import json


def encoded(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False, allow_nan=False).encode("utf-8")


def check(condition, code="INVALID_REQUEST", status=400):
    if not condition:
        raise ApiError(status, code)


class ApiError(Exception):
    def __init__(self, status, code):
        self.status, self.code = status, code
        super().__init__(code)


def opaque(value):
    return isinstance(value, str) and 0 < len(value) <= 200 and not any(ord(c) < 32 or ord(c) == 127 for c in value)


def integer(value, minimum=0):
    return type(value) is int and minimum <= value < 2**63 - 1


def exact_keys(value, required, optional=()):
    check(isinstance(value, dict) and set(required) <= value.keys() and value.keys() <= set(required) | set(optional))
