"""Suggestion generation and notification endpoints."""

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel

from ...models.suggestion import SuggestionResponse, ActionableNotification
from ...services.vault_parser import VaultParser
from ...services.vault_writer import VaultWriter
from ...services.llm_engine import LLMEngine
from ...services.homeassistant import HomeAssistantClient

router = APIRouter(prefix="/suggestions", tags=["suggestions"])


class GenerateRequest(BaseModel):
    """Request to generate suggestions with optional feedback."""

    feedback: str | None = None


class GenerateResponse(BaseModel):
    """Response from suggestion generation."""

    contact_name: str
    phone_number: str | None
    suggestion: SuggestionResponse
    notification_sent: bool


@router.get("/pending", response_model=list[ActionableNotification])
async def get_pending_suggestions():
    """Get all conversations needing responses with generated suggestions.

    This endpoint generates suggestions for ALL pending conversations.
    Use for batch processing or dashboard display.
    """
    parser = VaultParser()
    writer = VaultWriter()
    llm = LLMEngine()

    conversations = parser.get_pending_conversations()
    notifications: list[ActionableNotification] = []

    # Read user context from vault
    user_context = writer.read_user_context()

    for conv in conversations:
        if not conv.last_message:
            continue

        # Get relationship context
        relationship = parser.get_contact_relationship(conv.contact_name)
        relationship_context = relationship.context_string if relationship else None

        try:
            suggestion = await llm.generate_suggestions(
                conversation=conv,
                relationship_context=relationship_context,
                user_context=user_context,
            )

            if suggestion.response_needed and suggestion.suggestions:
                notifications.append(
                    ActionableNotification(
                        title=f"Reply to {conv.contact_name}",
                        message=suggestion.context_summary or conv.last_message.body[:100],
                        contact_name=conv.contact_name,
                        phone_number=conv.phone_number or "",
                        suggestions=suggestion.suggestions,
                    )
                )

                # Write AI log
                writer.write_ai_log(
                    contact_name=conv.contact_name,
                    phone_number=conv.phone_number,
                    last_message=conv.last_message.body,
                    suggestion=suggestion,
                )
        except Exception as e:
            print(f"Error generating suggestions for {conv.contact_name}: {e}")
            continue

    return notifications


@router.post("/generate/{contact_name}", response_model=GenerateResponse)
async def generate_suggestions(contact_name: str, request: GenerateRequest | None = None):
    """Generate suggestions for a specific contact.

    Args:
        contact_name: Name of the contact
        request: Optional request body with feedback for regeneration
    """
    parser = VaultParser()
    writer = VaultWriter()
    llm = LLMEngine()

    conversation = parser.get_conversation_by_contact(contact_name)
    if not conversation:
        raise HTTPException(status_code=404, detail=f"Conversation not found: {contact_name}")

    if not conversation.last_message:
        raise HTTPException(status_code=400, detail="No messages in conversation")

    # Get contexts
    user_context = writer.read_user_context()
    relationship = parser.get_contact_relationship(contact_name)
    relationship_context = relationship.context_string if relationship else None

    feedback = request.feedback if request else None

    suggestion = await llm.generate_suggestions(
        conversation=conversation,
        relationship_context=relationship_context,
        user_context=user_context,
        feedback=feedback,
    )

    # Write AI log
    writer.write_ai_log(
        contact_name=conversation.contact_name,
        phone_number=conversation.phone_number,
        last_message=conversation.last_message.body,
        suggestion=suggestion,
    )

    return GenerateResponse(
        contact_name=conversation.contact_name,
        phone_number=conversation.phone_number,
        suggestion=suggestion,
        notification_sent=False,
    )


@router.post("/push/{contact_name}", response_model=GenerateResponse)
async def generate_and_push(contact_name: str, request: GenerateRequest | None = None):
    """Generate suggestions and push notification to Home Assistant.

    Args:
        contact_name: Name of the contact
        request: Optional request body with feedback for regeneration
    """
    parser = VaultParser()
    writer = VaultWriter()
    llm = LLMEngine()
    ha = HomeAssistantClient()

    conversation = parser.get_conversation_by_contact(contact_name)
    if not conversation:
        raise HTTPException(status_code=404, detail=f"Conversation not found: {contact_name}")

    if not conversation.last_message:
        raise HTTPException(status_code=400, detail="No messages in conversation")

    # Get contexts
    user_context = writer.read_user_context()
    relationship = parser.get_contact_relationship(contact_name)
    relationship_context = relationship.context_string if relationship else None

    feedback = request.feedback if request else None

    suggestion = await llm.generate_suggestions(
        conversation=conversation,
        relationship_context=relationship_context,
        user_context=user_context,
        feedback=feedback,
    )

    # Write AI log
    writer.write_ai_log(
        contact_name=conversation.contact_name,
        phone_number=conversation.phone_number,
        last_message=conversation.last_message.body,
        suggestion=suggestion,
    )

    # Send notification if response is needed
    notification_sent = False
    if suggestion.response_needed and suggestion.suggestions:
        notification = ActionableNotification(
            title=f"Reply to {conversation.contact_name}",
            message=suggestion.context_summary or conversation.last_message.body[:100],
            contact_name=conversation.contact_name,
            phone_number=conversation.phone_number or "",
            suggestions=suggestion.suggestions,
        )
        notification_sent = await ha.send_suggestion_notification(notification)

    return GenerateResponse(
        contact_name=conversation.contact_name,
        phone_number=conversation.phone_number,
        suggestion=suggestion,
        notification_sent=notification_sent,
    )
