"""Parse ARIA vault markdown files."""

import re
from datetime import datetime
from pathlib import Path
from typing import Optional

from ..config import settings
from ..models.message import Conversation, ParsedMessage
from ..models.contact import ContactRelationship


class VaultParser:
    """Parser for ARIA vault markdown files."""

    # Regex patterns matching VaultRepository.kt
    DATE_PATTERN = re.compile(r"^## (\d{4}-\d{2}-\d{2})$")
    MESSAGE_PATTERN = re.compile(r"^\*\*(\d{2}:\d{2}) - (.+?)\*\*$")

    def __init__(self, vault_path: Path | None = None):
        self.vault_path = vault_path or settings.vault_path
        self.aria_path = self.vault_path / settings.aria_folder

    @property
    def messages_path(self) -> Path:
        return self.aria_path / "Messages"

    @property
    def contacts_path(self) -> Path:
        return self.aria_path / "Contacts"

    def get_all_conversations(self) -> list[Conversation]:
        """Parse all conversation markdown files."""
        conversations = []

        if not self.messages_path.exists():
            return conversations

        for md_file in self.messages_path.glob("*.md"):
            try:
                conv = self.parse_conversation_file(md_file)
                if conv and conv.messages:
                    conversations.append(conv)
            except Exception as e:
                print(f"Error parsing {md_file}: {e}")

        return conversations

    def get_pending_conversations(self) -> list[Conversation]:
        """Get all conversations that need a response."""
        return [c for c in self.get_all_conversations() if c.needs_response]

    def parse_conversation_file(self, file_path: Path) -> Optional[Conversation]:
        """Parse a single conversation markdown file.

        Expected format:
        ```
        # Contact Name
        +1234567890

        ---

        ## 2024-12-23

        **10:32 - John Smith**
        Message body here

        **10:45 - Me**
        Reply body
        ```
        """
        if not file_path.exists():
            return None

        content = file_path.read_text(encoding="utf-8")
        lines = content.split("\n")

        # Extract header info
        contact_name = None
        phone_number = None

        if lines and lines[0].startswith("# "):
            contact_name = lines[0][2:].strip()

        if len(lines) > 1:
            second_line = lines[1].strip()
            # Phone number starts with + or is all digits/dashes
            if second_line.startswith("+") or (
                second_line.replace("-", "").replace(" ", "").isdigit() and len(second_line) >= 7
            ):
                phone_number = second_line

        # Parse messages
        messages = self._parse_messages(content, contact_name or file_path.stem)

        if not contact_name:
            contact_name = file_path.stem.replace("_", " ")

        return Conversation(
            contact_name=contact_name,
            phone_number=phone_number,
            messages=messages,
            file_path=str(file_path),
        )

    def _parse_messages(self, content: str, display_name: str) -> list[ParsedMessage]:
        """Parse markdown content into structured messages.

        Matches the parsing logic in VaultRepository.kt parseConversationMarkdown()
        """
        messages: list[ParsedMessage] = []
        lines = content.split("\n")

        current_date: str | None = None
        current_time: str | None = None
        current_speaker: str | None = None
        current_body: list[str] = []

        def save_current_message():
            nonlocal current_body
            if current_date and current_time and current_speaker:
                body = "\n".join(current_body).strip()
                if body:
                    try:
                        # Parse timestamp from date + time
                        dt = datetime.strptime(f"{current_date} {current_time}", "%Y-%m-%d %H:%M")
                        messages.append(
                            ParsedMessage(
                                timestamp=dt,
                                speaker=current_speaker,
                                body=body,
                                is_outgoing=(current_speaker == "Me"),
                            )
                        )
                    except ValueError:
                        pass  # Skip malformed messages
            current_body = []

        for line in lines:
            # Check for date header
            date_match = self.DATE_PATTERN.match(line)
            if date_match:
                save_current_message()
                current_date = date_match.group(1)
                current_time = None
                current_speaker = None
                continue

            # Check for message header
            msg_match = self.MESSAGE_PATTERN.match(line)
            if msg_match:
                save_current_message()
                current_time = msg_match.group(1)
                current_speaker = msg_match.group(2)
                continue

            # Skip header lines and separators
            if line.startswith("# ") or line == "---" or not line.strip():
                if current_speaker is None:
                    continue

            # Accumulate body text (skip attachment links)
            if current_speaker and not line.startswith("![[") and not line.startswith("[["):
                current_body.append(line)

        # Save last message
        save_current_message()

        return sorted(messages, key=lambda m: m.timestamp)

    def get_contact_relationship(self, contact_name: str) -> Optional[ContactRelationship]:
        """Parse contact relationship metadata from Contacts folder.

        Expected format:
        ```
        ---
        relationship: Friend
        birthday: 1990-05-15
        ---

        # John Smith

        ## Contact Info
        ...

        ## Notes
        ...
        ```
        """
        # Try different filename formats
        sanitized = contact_name.replace(" ", "_")
        possible_names = [
            f"{sanitized}.md",
            f"{contact_name}.md",
            f"{contact_name.replace(' ', '_')}.md",
        ]

        contact_file = None
        for name in possible_names:
            path = self.contacts_path / name
            if path.exists():
                contact_file = path
                break

        if not contact_file:
            return None

        content = contact_file.read_text(encoding="utf-8")
        return self._parse_contact_markdown(contact_name, content)

    def _parse_contact_markdown(self, name: str, content: str) -> ContactRelationship:
        """Parse contact markdown into ContactRelationship."""
        relationship_type = None
        birthday = None
        notes = None
        important_dates: dict[str, str] = {}
        phone_number = None

        lines = content.split("\n")
        in_frontmatter = False
        in_notes = False
        notes_lines: list[str] = []

        for line in lines:
            stripped = line.strip()

            # YAML frontmatter
            if stripped == "---":
                in_frontmatter = not in_frontmatter
                continue

            if in_frontmatter:
                if stripped.startswith("relationship:"):
                    relationship_type = stripped.split(":", 1)[1].strip()
                elif stripped.startswith("birthday:"):
                    birthday = stripped.split(":", 1)[1].strip()

            # Notes section
            if stripped.lower() == "## notes":
                in_notes = True
                continue
            elif stripped.startswith("## "):
                in_notes = False

            if in_notes and stripped:
                notes_lines.append(stripped)

            # Phone number in contact info
            if stripped.startswith("- +") or (
                stripped.startswith("- ") and stripped[2:].replace("-", "").replace(" ", "").isdigit()
            ):
                phone_number = stripped[2:].strip()

        if notes_lines:
            notes = "\n".join(notes_lines)

        return ContactRelationship(
            name=name,
            phone_number=phone_number,
            relationship_type=relationship_type,
            birthday=birthday,
            notes=notes,
            important_dates=important_dates,
        )

    def get_conversation_by_contact(self, contact_name: str) -> Optional[Conversation]:
        """Find a conversation by contact name."""
        sanitized = (
            contact_name.replace(" ", "_")
            .replace("+", "")
            .replace("-", "")
        )

        # Try different filename patterns
        for md_file in self.messages_path.glob("*.md"):
            if sanitized.lower() in md_file.stem.lower():
                return self.parse_conversation_file(md_file)

        return None

    def get_conversation_by_phone(self, phone_number: str) -> Optional[Conversation]:
        """Find a conversation by phone number."""
        # Normalize phone number (last 10 digits)
        normalized = phone_number.replace("-", "").replace(" ", "").replace("+", "")
        if len(normalized) > 10:
            normalized = normalized[-10:]

        for conv in self.get_all_conversations():
            if conv.phone_number:
                conv_normalized = (
                    conv.phone_number.replace("-", "").replace(" ", "").replace("+", "")
                )
                if len(conv_normalized) > 10:
                    conv_normalized = conv_normalized[-10:]
                if conv_normalized == normalized:
                    return conv

        return None
