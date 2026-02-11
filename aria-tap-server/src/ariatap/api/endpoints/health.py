"""Health check endpoints."""

from fastapi import APIRouter

from ...config import settings
from ...services.vault_parser import VaultParser
from ...services.llm_engine import LLMEngine
from ...services.homeassistant import HomeAssistantClient

router = APIRouter(prefix="/health", tags=["health"])


@router.get("")
async def health_check():
    """Basic health check."""
    return {"status": "ok", "service": "ariatap"}


@router.get("/detailed")
async def detailed_health_check():
    """Detailed health check with service status."""
    results = {
        "status": "ok",
        "vault": {"status": "unknown"},
        "anthropic": {"status": "unknown"},
        "homeassistant": {"status": "unknown"},
    }

    # Check vault access
    try:
        parser = VaultParser()
        if parser.messages_path.exists():
            conversations = parser.get_all_conversations()
            results["vault"] = {
                "status": "ok",
                "path": str(parser.messages_path),
                "conversations": len(conversations),
            }
        else:
            results["vault"] = {
                "status": "error",
                "error": f"Path not found: {parser.messages_path}",
            }
    except Exception as e:
        results["vault"] = {"status": "error", "error": str(e)}

    # Check Anthropic API
    try:
        if settings.anthropic_api_key:
            llm = LLMEngine()
            if await llm.test_connection():
                results["anthropic"] = {"status": "ok", "model": settings.anthropic_model}
            else:
                results["anthropic"] = {"status": "error", "error": "Connection failed"}
        else:
            results["anthropic"] = {"status": "not_configured"}
    except Exception as e:
        results["anthropic"] = {"status": "error", "error": str(e)}

    # Check Home Assistant
    try:
        if settings.ha_token:
            ha = HomeAssistantClient()
            if await ha.test_connection():
                results["homeassistant"] = {"status": "ok", "url": settings.ha_url}
            else:
                results["homeassistant"] = {"status": "error", "error": "Connection failed"}
        else:
            results["homeassistant"] = {"status": "not_configured"}
    except Exception as e:
        results["homeassistant"] = {"status": "error", "error": str(e)}

    # Overall status
    if any(r.get("status") == "error" for r in results.values() if isinstance(r, dict)):
        results["status"] = "degraded"

    return results
