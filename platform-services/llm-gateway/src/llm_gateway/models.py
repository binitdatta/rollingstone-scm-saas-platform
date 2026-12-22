"""The models the gateway knows, their list prices, and the arithmetic of cost: the worst-case estimate reserved before a
call and the rating of the usage the provider reports after it.

Prices are list prices per million tokens in USD (Claude API, 2026-12). They are seed values: the price book in
scm_ai_cost_db (price_component) is what rating reads, so a price change is a new price version there, not a code change.
Cache writes are priced 1.25x input (5 minutes) and 2x input (1 hour).

Opus 5.5 and Sonnet 5.5 calls get server-side refusal fallbacks (`fallbacks: "default"`): a request the model's safety
classifiers decline is re-run by the API on another model, billed at that model's prices. So the worst case of such a call
uses the most expensive model it may fall back to (Opus 5 / Opus 4.8 for Opus 5.5, Sonnet 5 for Sonnet 5.5).
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from decimal import ROUND_HALF_UP, Decimal
from typing import Any, Iterable

MILLION = 1_000_000
CENT6 = Decimal("0.000001")
CATEGORIES = ("INPUT", "OUTPUT", "CACHE_READ", "CACHE_WRITE_5M", "CACHE_WRITE_1H")
FALLBACK_BETA = "server-side-fallback-2026-07-01"


@dataclass(frozen=True)
class Prices:
    input: Decimal
    output: Decimal
    cache_read: Decimal
    cache_write_5m: Decimal
    cache_write_1h: Decimal

    def by_category(self) -> dict[str, Decimal]:
        return {"INPUT": self.input, "OUTPUT": self.output, "CACHE_READ": self.cache_read, "CACHE_WRITE_5M": self.cache_write_5m,
                "CACHE_WRITE_1H": self.cache_write_1h}


def _p(i: str, o: str, r: str, w5: str, w1: str) -> Prices:
    return Prices(Decimal(i), Decimal(o), Decimal(r), Decimal(w5), Decimal(w1))


@dataclass(frozen=True)
class ModelSpec:
    code: str
    name: str
    deployable: bool                 # an agent may be routed to it (else: a refusal-fallback target, priced only)
    prices: Prices
    long_prices: Prices | None = None
    long_threshold: int | None = None   # prompt tokens above which long_prices apply
    fallbacks: tuple[str, ...] = ()     # models the API may fall back to with fallbacks: "default"
    context_limit: int = 1_000_000
    output_limit: int = 128_000
    effort_default: str = "medium"


MODELS: dict[str, ModelSpec] = {m.code: m for m in [
    ModelSpec("claude-opus-5-5", "Claude Opus 5.5", True, _p("4", "20", "0.20", "5", "8"),
              fallbacks=("claude-opus-5", "claude-opus-4-8")),
    ModelSpec("claude-sonnet-5-5", "Claude Sonnet 5.5", True, _p("2", "10", "0.10", "2.50", "4"), fallbacks=("claude-sonnet-5",),
              effort_default="high"),
    ModelSpec("claude-haiku-5-5", "Claude Haiku 5.5", True, _p("0.10", "0.50", "0.01", "0.125", "0.20"),
              long_prices=_p("0.50", "2.50", "0.05", "0.625", "1.00"), long_threshold=100_000),
    ModelSpec("claude-opus-5", "Claude Opus 5 (refusal fallback)", False, _p("5", "25", "0.50", "6.25", "10")),
    ModelSpec("claude-opus-4-8", "Claude Opus 4.8 (refusal fallback)", False, _p("5", "25", "0.50", "6.25", "10")),
    ModelSpec("claude-sonnet-5", "Claude Sonnet 5 (refusal fallback)", False, _p("2", "10", "0.20", "2.50", "4")),
]}
DEPLOYABLE = [m.code for m in MODELS.values() if m.deployable]


def money(x: Decimal) -> Decimal:
    return x.quantize(CENT6, rounding=ROUND_HALF_UP)


# ---------------------------------------------------------------------------------------------------------- estimate
IMAGE_TOKENS = 6_000          # a generous allowance per image block (its base64 bytes are not text)


def _walk(value: Any, acc: list[int]) -> None:
    """acc = [text characters, images]. Base64 image data counts as one image; other base64 data (PDFs) by its length/4."""
    if isinstance(value, dict):
        src = value.get("source") if value.get("type") in ("image", "document") else None
        if isinstance(src, dict) and src.get("type") == "base64":
            if value.get("type") == "image":
                acc[1] += 1
            else:
                acc[0] += len(str(src.get("data", ""))) // 4
            for k, v in value.items():
                if k != "source":
                    _walk(v, acc)
            return
        for k, v in value.items():
            acc[0] += len(k)
            _walk(v, acc)
    elif isinstance(value, list):
        for v in value:
            _walk(v, acc)
    elif isinstance(value, str):
        acc[0] += len(value)
    elif value is not None:
        acc[0] += len(str(value))


def estimate_input_tokens(body: dict[str, Any]) -> int:
    """A deliberately high count of the prompt: about one token per 3 characters (real text is nearer 4), plus images.
    Only the fields that become the prompt count."""
    acc = [0, 0]
    for k in ("system", "messages", "tools", "tool_choice", "output_config", "mcp_servers"):
        if k in body:
            _walk(body[k], acc)
    return math.ceil(acc[0] / 3) + acc[1] * IMAGE_TOKENS + 64


def uses_cache(body: dict[str, Any]) -> tuple[bool, bool]:
    """(any cache_control at all, a 1-hour one)."""
    text = repr(body.get("cache_control")) + repr(body.get("system")) + repr(body.get("tools")) + repr(body.get("messages"))
    return "cache_control" in text or body.get("cache_control") is not None, "'1h'" in text


def prices_for(code: str, prompt_tokens: int, book: dict[str, Prices] | None = None) -> Prices:
    """Prices of one model for a prompt of this size: the price book's when given, else the seed list prices."""
    spec = MODELS.get(code)
    if book and code in book:
        base = book[code]
        long = book.get(code + "#LONG")
    else:
        base = spec.prices if spec else max((m.prices for m in MODELS.values()), key=lambda p: p.output)
        long = spec.long_prices if spec else None
    if spec and spec.long_threshold and long and prompt_tokens > spec.long_threshold:
        return long
    return base


def worst_case_cost(body: dict[str, Any], model: str, with_fallbacks: bool, book: dict[str, Prices] | None = None) -> tuple[Decimal, int]:
    """(USD, estimated prompt tokens) reserved before the call: the whole prompt at the dearest input rate it can be
    billed at (a cache write when the request marks cache breakpoints) and max_tokens of output, on the dearest model
    that may answer."""
    tokens = estimate_input_tokens(body)
    cache, one_hour = uses_cache(body)
    out = int(body.get("max_tokens") or 0)
    candidates = [model] + (list(MODELS[model].fallbacks) if with_fallbacks and model in MODELS else [])
    worst = Decimal(0)
    for code in candidates:
        p = prices_for(code, tokens, book)
        rate_in = p.cache_write_1h if one_hour else (p.cache_write_5m if cache else p.input)
        cost = (Decimal(tokens) * rate_in + Decimal(out) * p.output) / MILLION
        worst = max(worst, cost)
    return money(worst), tokens


# ---------------------------------------------------------------------------------------------------------- rating
@dataclass
class UsageItem:
    """One attempt of a call as the provider reported it (one entry of usage.iterations, or the top-level usage)."""
    model: str
    iteration_type: str                 # message | fallback_message
    input_tokens: int                   # uncached input (the API's input_tokens)
    output_tokens: int
    cache_read: int = 0
    cache_write_5m: int = 0
    cache_write_1h: int = 0
    estimated: bool = False

    @property
    def prompt_tokens(self) -> int:
        return self.input_tokens + self.cache_read + self.cache_write_5m + self.cache_write_1h

    def units(self) -> dict[str, int]:
        return {"INPUT": self.input_tokens, "OUTPUT": self.output_tokens, "CACHE_READ": self.cache_read,
                "CACHE_WRITE_5M": self.cache_write_5m, "CACHE_WRITE_1H": self.cache_write_1h}

    def cost(self, book: dict[str, Prices] | None = None) -> Decimal:
        rates = prices_for(self.model, self.prompt_tokens, book).by_category()
        return money(sum((Decimal(n) * rates[c] / MILLION for c, n in self.units().items()), Decimal(0)))


def _int(d: dict, k: str) -> int:
    try:
        return int(d.get(k) or 0)
    except (TypeError, ValueError):
        return 0


def usage_items(usage: dict[str, Any] | None, served_model: str, estimated: bool = False) -> list[UsageItem]:
    """The API's usage object -> one item per billed attempt. usage.iterations is the record of each attempt when present
    (server-side fallback); otherwise the top-level counts are the whole call."""
    usage = usage or {}
    rows = usage.get("iterations") if isinstance(usage.get("iterations"), list) and usage.get("iterations") else [usage]
    items = []
    for it in rows:
        if not isinstance(it, dict):
            continue
        cc = it.get("cache_creation") if isinstance(it.get("cache_creation"), dict) else None
        write_total = _int(it, "cache_creation_input_tokens")
        w1h = _int(cc, "ephemeral_1h_input_tokens") if cc else 0
        items.append(UsageItem(model=str(it.get("model") or served_model), iteration_type=str(it.get("type") or "message"),
                               input_tokens=_int(it, "input_tokens"), output_tokens=_int(it, "output_tokens"),
                               cache_read=_int(it, "cache_read_input_tokens"), cache_write_5m=max(write_total - w1h, 0),
                               cache_write_1h=w1h, estimated=estimated))
    return items


def total_cost(items: Iterable[UsageItem], book: dict[str, Prices] | None = None) -> Decimal:
    return money(sum((i.cost(book) for i in items), Decimal(0)))
