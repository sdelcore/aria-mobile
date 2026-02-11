"""Data models for Aria.tap."""

from .message import Conversation, ParsedMessage
from .contact import ContactRelationship
from .suggestion import SuggestionRequest, SuggestionResponse, ActionableNotification

__all__ = [
    "Conversation",
    "ParsedMessage",
    "ContactRelationship",
    "SuggestionRequest",
    "SuggestionResponse",
    "ActionableNotification",
]
