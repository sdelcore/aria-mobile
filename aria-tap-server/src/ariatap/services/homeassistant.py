"""Home Assistant REST API client."""

from datetime import datetime, timedelta
from typing import Any

import httpx

from ..config import settings
from ..models.suggestion import ActionableNotification


class HomeAssistantClient:
    """Client for interacting with Home Assistant REST API."""

    def __init__(
        self,
        url: str | None = None,
        token: str | None = None,
        device_id: str | None = None,
    ):
        self.base_url = (url or settings.ha_url).rstrip("/")
        self.token = token or settings.ha_token
        self.device_id = device_id or settings.mobile_device_id
        self.headers = {
            "Authorization": f"Bearer {self.token}",
            "Content-Type": "application/json",
        }

    async def get_calendar_events(self, hours: int = 168) -> list[dict[str, Any]]:
        """Fetch calendar events from Home Assistant calendar integration.

        Args:
            hours: Number of hours ahead to fetch events (default 168 = 1 week)

        Returns:
            List of calendar events with start, end, summary, etc.
        """
        async with httpx.AsyncClient() as client:
            # Get list of calendar entities
            resp = await client.get(
                f"{self.base_url}/api/states",
                headers=self.headers,
            )
            resp.raise_for_status()
            states = resp.json()

            calendars = [s for s in states if s["entity_id"].startswith("calendar.")]
            all_events: list[dict[str, Any]] = []

            now = datetime.now()
            start = now.isoformat()
            end = (now + timedelta(hours=hours)).isoformat()

            for cal in calendars:
                entity_id = cal["entity_id"]
                try:
                    cal_resp = await client.get(
                        f"{self.base_url}/api/calendars/{entity_id}",
                        params={"start": start, "end": end},
                        headers=self.headers,
                    )
                    if cal_resp.status_code == 200:
                        events = cal_resp.json()
                        for event in events:
                            event["calendar"] = entity_id
                        all_events.extend(events)
                except Exception:
                    continue  # Skip calendars that fail

            return all_events

    async def get_todo_items(self) -> list[dict[str, Any]]:
        """Fetch to-do items from Home Assistant todo integration (Google Tasks).

        Returns:
            List of todo items with title, status, due date, etc.
        """
        async with httpx.AsyncClient() as client:
            # Get list of todo entities
            resp = await client.get(
                f"{self.base_url}/api/states",
                headers=self.headers,
            )
            resp.raise_for_status()
            states = resp.json()

            todos = [s for s in states if s["entity_id"].startswith("todo.")]
            all_items: list[dict[str, Any]] = []

            for todo in todos:
                entity_id = todo["entity_id"]
                try:
                    # Get items for this todo list
                    items_resp = await client.post(
                        f"{self.base_url}/api/services/todo/get_items",
                        headers=self.headers,
                        json={"entity_id": entity_id},
                    )
                    if items_resp.status_code == 200:
                        result = items_resp.json()
                        # Response format varies, handle both
                        if isinstance(result, list):
                            for item in result:
                                item["list"] = entity_id
                            all_items.extend(result)
                        elif isinstance(result, dict) and "items" in result:
                            for item in result["items"]:
                                item["list"] = entity_id
                            all_items.extend(result["items"])
                except Exception:
                    continue  # Skip lists that fail

            return all_items

    async def send_notification(
        self,
        title: str,
        message: str,
        actions: list[dict[str, str]] | None = None,
        data: dict[str, Any] | None = None,
    ) -> bool:
        """Send a notification via Home Assistant mobile app integration.

        Args:
            title: Notification title
            message: Notification body
            actions: List of action buttons (max 3 on Android)
                Each action: {"action": "ACTION_ID", "title": "Button Text"}
            data: Additional data to include in notification

        Returns:
            True if notification was sent successfully
        """
        payload: dict[str, Any] = {
            "title": title,
            "message": message,
        }

        if actions or data:
            payload["data"] = data or {}

        if actions:
            # HA supports up to 3 action buttons on Android
            payload["data"]["actions"] = [
                {"action": a["action"], "title": a["title"]} for a in actions[:3]
            ]

        async with httpx.AsyncClient() as client:
            resp = await client.post(
                f"{self.base_url}/api/services/notify/{self.device_id}",
                headers=self.headers,
                json=payload,
            )
            return resp.status_code in (200, 201)

    async def send_suggestion_notification(
        self, notification: ActionableNotification
    ) -> bool:
        """Send an actionable notification with suggestion buttons.

        Args:
            notification: ActionableNotification with title, message, and suggestions

        Returns:
            True if notification was sent successfully
        """
        # Create action buttons for each suggestion (max 3)
        actions = [
            {"action": f"REPLY_{i}", "title": s[:30]}  # Truncate for button display
            for i, s in enumerate(notification.suggestions[:3])
        ]

        # Include full suggestions and phone number in data for action handling
        data = {
            "phone_number": notification.phone_number,
            "contact_name": notification.contact_name,
            "suggestions": notification.suggestions,
        }

        return await self.send_notification(
            title=notification.title,
            message=notification.message,
            actions=actions,
            data=data,
        )

    async def trigger_sms_send(self, phone_number: str, message: str) -> bool:
        """Trigger an intent to ARIA app to send an SMS.

        Uses Home Assistant's notification command_broadcast_intent to send
        an intent that ARIA's ExternalSmsSendReceiver will handle.

        Args:
            phone_number: Destination phone number
            message: SMS message body

        Returns:
            True if the intent was triggered successfully
        """
        payload = {
            "message": "command_broadcast_intent",
            "data": {
                "intent_action": "com.aria.app.SEND_SMS",
                "intent_package_name": "com.aria.app",
                "intent_extras": f"phone_number:{phone_number},message:{message}",
            },
        }

        async with httpx.AsyncClient() as client:
            resp = await client.post(
                f"{self.base_url}/api/services/notify/{self.device_id}",
                headers=self.headers,
                json=payload,
            )
            return resp.status_code in (200, 201)

    async def test_connection(self) -> bool:
        """Test the Home Assistant API connection.

        Returns:
            True if connection is successful
        """
        try:
            async with httpx.AsyncClient() as client:
                resp = await client.get(
                    f"{self.base_url}/api/",
                    headers=self.headers,
                )
                return resp.status_code == 200
        except Exception:
            return False

    async def get_states(self) -> list[dict[str, Any]]:
        """Get all entity states from Home Assistant.

        Returns:
            List of all entity states
        """
        async with httpx.AsyncClient() as client:
            resp = await client.get(
                f"{self.base_url}/api/states",
                headers=self.headers,
            )
            resp.raise_for_status()
            return resp.json()
