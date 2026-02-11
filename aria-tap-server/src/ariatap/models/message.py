"""Message and conversation models."""

from datetime import datetime
from typing import Optional
from pydantic import BaseModel


class ParsedMessage(BaseModel):
    """A single message parsed from the vault."""

    timestamp: datetime
    speaker: str
    body: str
    is_outgoing: bool

    @property
    def is_incoming(self) -> bool:
        return not self.is_outgoing


class Conversation(BaseModel):
    """A conversation with a contact."""

    contact_name: str
    phone_number: Optional[str] = None
    messages: list[ParsedMessage] = []
    file_path: Optional[str] = None

    @property
    def last_message_at(self) -> Optional[datetime]:
        """Timestamp of the most recent message."""
        if not self.messages:
            return None
        return max(m.timestamp for m in self.messages)

    @property
    def last_message(self) -> Optional[ParsedMessage]:
        """The most recent message."""
        if not self.messages:
            return None
        return max(self.messages, key=lambda m: m.timestamp)

    @property
    def needs_response(self) -> bool:
        """Check if the last incoming message needs a response.

        Returns True if:
        - There are messages
        - The last incoming message has no outgoing message after it
        """
        if not self.messages:
            return False

        # Sort by timestamp
        sorted_msgs = sorted(self.messages, key=lambda m: m.timestamp)

        # Find last incoming message
        last_incoming_idx = None
        for i, msg in enumerate(sorted_msgs):
            if msg.is_incoming:
                last_incoming_idx = i

        if last_incoming_idx is None:
            return False

        # Check if there's an outgoing message after it
        for msg in sorted_msgs[last_incoming_idx + 1 :]:
            if msg.is_outgoing:
                return False

        return True

    @property
    def message_count(self) -> int:
        return len(self.messages)


class ConversationSummary(BaseModel):
    """Summary of a conversation for listing."""

    contact_name: str
    phone_number: Optional[str]
    last_message_preview: str
    last_message_at: Optional[datetime]
    needs_response: bool
    message_count: int
