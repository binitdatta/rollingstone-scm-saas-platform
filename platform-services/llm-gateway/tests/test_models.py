"""Pricing without a database: the worst-case reservation and the rating of what the API reported."""
from __future__ import annotations

from decimal import Decimal

from llm_gateway.models import DEPLOYABLE, MODELS, total_cost, usage_items, worst_case_cost


def test_deployable_models_are_the_three_current_ones():
    assert DEPLOYABLE == ["claude-opus-5-5", "claude-sonnet-5-5", "claude-haiku-5-5"]
    assert MODELS["claude-haiku-5-5"].fallbacks == ()


def test_plain_call_is_priced_at_list_prices():
    items = usage_items({"input_tokens": 1000, "output_tokens": 500, "cache_read_input_tokens": 0, "cache_creation_input_tokens": 0},
                        "claude-opus-5-5")
    assert len(items) == 1 and items[0].iteration_type == "message"
    assert total_cost(items) == Decimal("0.014000")                       # 1000 x $4 + 500 x $20 per MTok


def test_cache_reads_and_writes_have_their_own_rates():
    usage = {"input_tokens": 100, "output_tokens": 100, "cache_read_input_tokens": 10_000, "cache_creation_input_tokens": 2000,
             "cache_creation": {"ephemeral_5m_input_tokens": 1500, "ephemeral_1h_input_tokens": 500}}
    [item] = usage_items(usage, "claude-sonnet-5-5")
    assert (item.cache_read, item.cache_write_5m, item.cache_write_1h) == (10_000, 1500, 500)
    # 100x2 + 100x10 + 10000x0.10 + 1500x2.50 + 500x4 = 200 + 1000 + 1000 + 3750 + 2000 = 7950 per MTok
    assert total_cost([item]) == Decimal("0.007950")


def test_haiku_prompts_over_100k_tokens_use_the_long_context_rates():
    [item] = usage_items({"input_tokens": 150_000, "output_tokens": 1000}, "claude-haiku-5-5")
    assert total_cost([item]) == Decimal("0.077500")                      # 150000 x $0.50 + 1000 x $2.50
    [short] = usage_items({"input_tokens": 50_000, "output_tokens": 1000}, "claude-haiku-5-5")
    assert total_cost([short]) == Decimal("0.005500")                     # 50000 x $0.10 + 1000 x $0.50


def test_a_refusal_fallback_bills_each_attempt_at_its_own_model():
    usage = {"input_tokens": 1000, "output_tokens": 500,
             "iterations": [{"type": "message", "model": "claude-opus-5-5", "input_tokens": 1000, "output_tokens": 0},
                            {"type": "fallback_message", "model": "claude-opus-4-8", "input_tokens": 1000, "output_tokens": 500}]}
    items = usage_items(usage, "claude-opus-4-8")
    assert [(i.model, i.iteration_type) for i in items] == [("claude-opus-5-5", "message"), ("claude-opus-4-8", "fallback_message")]
    assert total_cost(items) == Decimal("0.021500")                       # 0.004 declined + 0.0175 at $5 / $25


def test_the_reservation_covers_the_dearest_model_that_may_answer():
    body = {"model": "x", "max_tokens": 10_000, "messages": [{"role": "user", "content": "hello " * 300}]}
    alone, tokens = worst_case_cost(body, "claude-opus-5-5", False)
    with_fallback, _ = worst_case_cost(body, "claude-opus-5-5", True)
    assert tokens > 0 and with_fallback > alone
    assert alone >= Decimal("0.2")                                        # 10000 output tokens at $20 per MTok
    assert with_fallback >= Decimal("0.25")                               # ... at $25 for the fallback model
    cached = dict(body, cache_control={"type": "ephemeral"})
    assert worst_case_cost(cached, "claude-opus-5-5", False)[0] > alone   # a cache write costs more than plain input
