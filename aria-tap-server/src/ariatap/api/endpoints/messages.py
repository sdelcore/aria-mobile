"""Message-related API endpoints."""

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel

from ...models.message import Conversation, ConversationSummary
from ...services.vault_parser import VaultParser

router = APIRouter(prefix="/messages", tags=["messages"])


class ConversationListResponse(BaseModel):
    """Response containing list of conversations."""

    total: int
    pending: int
    conversations: list[ConversationSummary]


@router.get("/conversations", response_model=ConversationListResponse)
async def list_conversations():
    """List all conversations from the vault."""
    parser = VaultParser()
    conversations = parser.get_all_conversations()

    summaries = [
        ConversationSummary(
            contact_name=c.contact_name,
            phone_number=c.phone_number,
            last_message_preview=(c.last_message.body[:100] + "..." if c.last_message and len(c.last_message.body) > 100 else (c.last_message.body if c.last_message else "")),
            last_message_at=c.last_message_at,
            needs_response=c.needs_response,
            message_count=c.message_count,
        )
        for c in conversations
    ]

    # Sort by last message time, most recent first
    summaries.sort(key=lambda x: x.last_message_at or "", reverse=True)

    return ConversationListResponse(
        total=len(summaries),
        pending=sum(1 for s in summaries if s.needs_response),
        conversations=summaries,
    )


@router.get("/conversations/pending", response_model=list[ConversationSummary])
async def list_pending_conversations():
    """List conversations that need a response."""
    parser = VaultParser()
    conversations = parser.get_pending_conversations()

    return [
        ConversationSummary(
            contact_name=c.contact_name,
            phone_number=c.phone_number,
            last_message_preview=(c.last_message.body[:100] + "..." if c.last_message and len(c.last_message.body) > 100 else (c.last_message.body if c.last_message else "")),
            last_message_at=c.last_message_at,
            needs_response=True,
            message_count=c.message_count,
        )
        for c in conversations
    ]


@router.get("/conversations/{contact_name}", response_model=Conversation)
async def get_conversation(contact_name: str):
    """Get a specific conversation by contact name."""
    parser = VaultParser()
    conversation = parser.get_conversation_by_contact(contact_name)

    if not conversation:
        raise HTTPException(status_code=404, detail=f"Conversation not found: {contact_name}")

    return conversation


@router.get("/conversations/phone/{phone_number}", response_model=Conversation)
async def get_conversation_by_phone(phone_number: str):
    """Get a specific conversation by phone number."""
    parser = VaultParser()
    conversation = parser.get_conversation_by_phone(phone_number)

    if not conversation:
        raise HTTPException(status_code=404, detail=f"Conversation not found for: {phone_number}")

    return conversation
