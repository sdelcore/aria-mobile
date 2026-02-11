"""Aria.tap Server - FastAPI application entry point."""

import asyncio
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI

from .api import router
from .config import settings
from .services.vault_parser import VaultParser
from .services.vault_writer import VaultWriter
from .services.vault_watcher import VaultWatcher
from .services.llm_engine import LLMEngine
from .services.homeassistant import HomeAssistantClient
from .models.suggestion import ActionableNotification

# Global watcher instance
_watcher: VaultWatcher | None = None


async def on_vault_change(file_path: str) -> None:
    """Handle vault file changes - check for new messages needing response.

    This is called by the vault watcher when a Messages/*.md file changes.
    """
    print(f"Vault change detected: {file_path}")

    parser = VaultParser()
    writer = VaultWriter()
    llm = LLMEngine()
    ha = HomeAssistantClient()

    # Parse the changed file
    conversation = parser.parse_conversation_file(Path(file_path))

    if not conversation:
        print(f"  Could not parse conversation from {file_path}")
        return

    if not conversation.needs_response:
        print(f"  {conversation.contact_name}: No response needed")
        return

    if not conversation.last_message:
        print(f"  {conversation.contact_name}: No messages")
        return

    print(f"  {conversation.contact_name}: Generating suggestions...")

    # Get contexts
    user_context = writer.read_user_context()
    relationship = parser.get_contact_relationship(conversation.contact_name)
    relationship_context = relationship.context_string if relationship else None

    try:
        suggestion = await llm.generate_suggestions(
            conversation=conversation,
            relationship_context=relationship_context,
            user_context=user_context,
        )

        # Write AI log
        log_path = writer.write_ai_log(
            contact_name=conversation.contact_name,
            phone_number=conversation.phone_number,
            last_message=conversation.last_message.body,
            suggestion=suggestion,
        )
        print(f"  AI log written: {log_path}")

        # Send notification if response needed
        if suggestion.response_needed and suggestion.suggestions:
            notification = ActionableNotification(
                title=f"Reply to {conversation.contact_name}",
                message=suggestion.context_summary or conversation.last_message.body[:100],
                contact_name=conversation.contact_name,
                phone_number=conversation.phone_number or "",
                suggestions=suggestion.suggestions,
            )

            sent = await ha.send_suggestion_notification(notification)
            if sent:
                print(f"  Notification sent for {conversation.contact_name}")
            else:
                print(f"  Failed to send notification for {conversation.contact_name}")
        else:
            print(f"  No notification needed (response_needed={suggestion.response_needed})")

    except Exception as e:
        print(f"  Error generating suggestions: {e}")


@asynccontextmanager
async def lifespan(app: FastAPI):
    """Application lifespan handler - start/stop vault watcher."""
    global _watcher

    print("=" * 60)
    print("Aria.tap Server starting...")
    print(f"  Vault path: {settings.vault_path}")
    print(f"  HA URL: {settings.ha_url}")
    print(f"  Anthropic model: {settings.anthropic_model}")
    print("=" * 60)

    # Start vault watcher
    _watcher = VaultWatcher(debounce_seconds=2.0)
    loop = asyncio.get_event_loop()
    _watcher.start(on_vault_change, loop)

    yield

    # Stop vault watcher
    if _watcher:
        _watcher.stop()

    print("Aria.tap Server stopped")


# Create FastAPI application
app = FastAPI(
    title="Aria.tap",
    description="ARIA CRM/LLM Server - Message suggestions and insights",
    version="0.1.0",
    lifespan=lifespan,
)

# Include API router
app.include_router(router)


@app.get("/")
async def root():
    """Root endpoint with service info."""
    return {
        "service": "ariatap",
        "version": "0.1.0",
        "docs": "/docs",
        "health": "/api/health",
    }


def main():
    """Run the server using uvicorn."""
    import uvicorn

    uvicorn.run(
        "ariatap.main:app",
        host="0.0.0.0",
        port=8000,
        reload=settings.debug,
    )


if __name__ == "__main__":
    main()
