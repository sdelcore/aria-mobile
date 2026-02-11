"""Contact and relationship models."""

from typing import Optional
from pydantic import BaseModel


class ContactRelationship(BaseModel):
    """Relationship metadata for a contact."""

    name: str
    phone_number: Optional[str] = None
    relationship_type: Optional[str] = None  # Friend, Family, Work, etc.
    birthday: Optional[str] = None
    notes: Optional[str] = None
    important_dates: dict[str, str] = {}  # label -> date

    @property
    def context_string(self) -> str:
        """Generate context string for LLM prompt."""
        parts = []

        if self.relationship_type:
            parts.append(f"Relationship: {self.relationship_type}")

        if self.birthday:
            parts.append(f"Birthday: {self.birthday}")

        if self.notes:
            parts.append(f"Notes: {self.notes}")

        if self.important_dates:
            dates_str = ", ".join(f"{k}: {v}" for k, v in self.important_dates.items())
            parts.append(f"Important dates: {dates_str}")

        return "\n".join(parts) if parts else ""
