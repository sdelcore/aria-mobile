"""Suggestion-related models."""

from pydantic import BaseModel


class SuggestionRequest(BaseModel):
    """Request to generate suggestions for a contact."""

    contact_name: str
    phone_number: str
    conversation_context: list[str]  # Last N messages formatted
    relationship_context: str | None = None


class SuggestionResponse(BaseModel):
    """Response from LLM with suggestions."""

    context_summary: str
    response_needed: bool
    reason: str
    suggestions: list[str]  # 3 suggested replies


class ActionableNotification(BaseModel):
    """Notification payload to send via Home Assistant."""

    title: str
    message: str
    contact_name: str
    phone_number: str
    suggestions: list[str]  # Max 3 for HA action buttons


class NotificationActionPayload(BaseModel):
    """Payload received when user taps a notification action."""

    action: str  # REPLY_0, REPLY_1, REPLY_2
    phone_number: str
    suggestions: list[str]


class SendSmsRequest(BaseModel):
    """Request to send an SMS via Home Assistant -> ARIA."""

    phone_number: str
    message: str
