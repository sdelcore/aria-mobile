"""LLM engine for generating message suggestions using Anthropic Claude."""

import re
from datetime import datetime, timedelta

import anthropic

from ..config import settings
from ..models.message import Conversation, ParsedMessage
from ..models.suggestion import SuggestionResponse

SYSTEM_PROMPT = """You are helping analyze and compose SMS reply suggestions. Based on the conversation history, determine if a response is needed and generate exactly 3 brief, natural reply options.

Rules:
- Keep replies short (1-2 sentences max, like real texts)
- IMPORTANT: Match the user's speaking style - analyze their sent messages ("Me:") for tone, vocabulary, capitalization habits, and texting style, then mimic it
- IMPORTANT: Consider who you're texting based on the contact name. For family (Mom, Dad, parents, grandparents) use respectful, warm language - no slang like "man", "dude", "bro". For friends, casual slang is fine if the user uses it.
- Provide varied options (positive, neutral, and if appropriate a declining option)
- Do not use emojis unless the user already uses them in their messages
- Be conversational and natural

Format your response as:
Context: [1-line summary of what this conversation is about]
Response Needed: [YES/NO]
Reason: [1-line explanation of why a response is or isn't needed]
1. [first suggestion]
2. [second suggestion]
3. [third suggestion]

Response Needed Guidelines:
- YES: Questions, requests, invitations, time-sensitive matters, emotional messages needing acknowledgment
- NO: Simple acknowledgments (ok, thanks, got it), automated messages, spam, messages where the conversation is clearly concluded"""


class LLMEngine:
    """Engine for generating message suggestions using Anthropic Claude."""

    # Response parsing patterns
    SUGGESTION_PATTERN = re.compile(r"^[1-3][.):\s]+\[?(.+?)\]?$")

    def __init__(self, api_key: str | None = None, model: str | None = None):
        self.api_key = api_key or settings.anthropic_api_key
        self.model = model or settings.anthropic_model
        self._client: anthropic.Anthropic | None = None

    @property
    def client(self) -> anthropic.Anthropic:
        if self._client is None:
            self._client = anthropic.Anthropic(api_key=self.api_key)
        return self._client

    async def generate_suggestions(
        self,
        conversation: Conversation,
        relationship_context: str | None = None,
        user_context: str | None = None,
        feedback: str | None = None,
    ) -> SuggestionResponse:
        """Generate reply suggestions for a conversation.

        Args:
            conversation: The conversation with message history
            relationship_context: Optional context about the contact relationship
            user_context: Optional context about the user (from ARIA/Config.md)
            feedback: Optional user feedback for regeneration

        Returns:
            SuggestionResponse with context, classification, and suggestions
        """
        user_prompt = self._build_prompt(
            conversation=conversation,
            relationship_context=relationship_context,
            user_context=user_context,
            feedback=feedback,
        )

        response = self.client.messages.create(
            model=self.model,
            max_tokens=300,
            system=SYSTEM_PROMPT,
            messages=[{"role": "user", "content": user_prompt}],
        )

        content = response.content[0].text
        return self._parse_response(content)

    def _build_prompt(
        self,
        conversation: Conversation,
        relationship_context: str | None = None,
        user_context: str | None = None,
        feedback: str | None = None,
    ) -> str:
        """Build the user prompt for the LLM.

        Matches the prompt building logic from the Android app.
        """
        parts: list[str] = []

        # Add user context if provided
        if user_context:
            parts.append(f"About the user: {user_context}\n")

        # Add relationship context if provided
        if relationship_context:
            parts.append(f"About this contact:\n{relationship_context}\n")

        # Add feedback if regenerating
        if feedback:
            parts.append(f"User feedback on previous suggestions: {feedback}\n")
            parts.append("Please generate new suggestions taking this feedback into account.\n")

        parts.append(f"Recent conversation with {conversation.contact_name}:\n")

        # Get recent messages (last 4 days OR last 5 messages, whichever is fewer)
        recent_messages = self._get_recent_messages(conversation.messages)

        for msg in recent_messages:
            time_str = msg.timestamp.strftime("%Y-%m-%d %H:%M")
            speaker = "Me" if msg.is_outgoing else conversation.contact_name
            parts.append(f"[{time_str}] {speaker}: {msg.body}")

        parts.append("\nGenerate 3 reply suggestions:")

        return "\n".join(parts)

    def _get_recent_messages(
        self, messages: list[ParsedMessage], days: int = 4, max_count: int = 5
    ) -> list[ParsedMessage]:
        """Get recent messages for context.

        Returns messages from the last N days OR the last M messages,
        whichever results in fewer messages.
        """
        if not messages:
            return []

        cutoff = datetime.now() - timedelta(days=days)
        recent_by_time = [m for m in messages if m.timestamp > cutoff]
        recent_by_count = sorted(messages, key=lambda m: m.timestamp)[-max_count:]

        # Use whichever is smaller
        if len(recent_by_time) <= len(recent_by_count):
            return sorted(recent_by_time, key=lambda m: m.timestamp)
        return recent_by_count

    def _parse_response(self, content: str) -> SuggestionResponse:
        """Parse LLM response into structured suggestion.

        Expected format:
        Context: [summary]
        Response Needed: [YES/NO]
        Reason: [explanation]
        1. [suggestion]
        2. [suggestion]
        3. [suggestion]
        """
        lines = content.strip().split("\n")
        context_summary = ""
        response_needed = True  # Default to true
        reason = ""
        suggestions: list[str] = []

        for line in lines:
            trimmed = line.strip()

            # Extract context line
            if trimmed.lower().startswith("context:"):
                context_summary = trimmed.split(":", 1)[1].strip().strip("[]")

            # Extract response needed
            elif trimmed.lower().startswith("response needed:"):
                value = trimmed.split(":", 1)[1].strip().strip("[]").upper()
                response_needed = value in ("YES", "TRUE", "Y")

            # Extract reason
            elif trimmed.lower().startswith("reason:"):
                reason = trimmed.split(":", 1)[1].strip().strip("[]")

            # Extract suggestions (numbered lines)
            elif trimmed and trimmed[0].isdigit():
                match = self.SUGGESTION_PATTERN.match(trimmed)
                if match:
                    suggestion = match.group(1).strip()
                    if suggestion:
                        suggestions.append(suggestion)

        return SuggestionResponse(
            context_summary=context_summary,
            response_needed=response_needed,
            reason=reason,
            suggestions=suggestions[:3],  # Max 3 suggestions
        )

    async def test_connection(self) -> bool:
        """Test the Anthropic API connection."""
        try:
            response = self.client.messages.create(
                model=self.model,
                max_tokens=10,
                messages=[{"role": "user", "content": "Hi"}],
            )
            return bool(response.content)
        except Exception:
            return False
