"""The AI model, always through the gateway. It has fallback, budgets and the provider's keys."""
import hashlib
import hmac
import os

from langchain_core.language_models import BaseChatModel
from langchain_openai import ChatOpenAI


def shop_key(shop: str, secret: str) -> str:
    """The shop's key for the gateway. See ShopKeys.java."""
    return f"{shop}.{hmac.new(secret.encode(), shop.encode(), hashlib.sha256).hexdigest()}"


def build_model(shop: str) -> BaseChatModel:
    return ChatOpenAI(
        model=os.getenv("ROUTE", "support"),
        base_url=os.getenv("GATEWAY_URL", "http://127.0.0.1:8100") + "/v1",
        api_key=shop_key(shop, os.environ["GATEWAY_SECRET"]),
        temperature=0,
        seed=0,
        max_completion_tokens=1024,
        # Qwen thinks aloud unless told not to, which takes much longer on a laptop.
        reasoning_effort=os.getenv("REASONING", "none"),
        timeout=300,
        # The gateway already tries other providers.
        max_retries=0,
    )
