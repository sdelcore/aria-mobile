"""Calendar and to-do endpoints (data from Home Assistant)."""

from typing import Any

from fastapi import APIRouter, HTTPException

from ...services.homeassistant import HomeAssistantClient

router = APIRouter(prefix="/calendar", tags=["calendar"])


@router.get("/events")
async def get_calendar_events(hours: int = 168) -> list[dict[str, Any]]:
    """Get upcoming calendar events from Home Assistant.

    Args:
        hours: Number of hours ahead to fetch (default 168 = 1 week)

    Returns:
        List of calendar events with start, end, summary, etc.
    """
    ha = HomeAssistantClient()

    try:
        events = await ha.get_calendar_events(hours=hours)
        return events
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Failed to fetch calendar events: {e}")


@router.get("/todos")
async def get_todo_items() -> list[dict[str, Any]]:
    """Get to-do items from Home Assistant (Google Tasks sync).

    Returns:
        List of todo items with title, status, due date, etc.
    """
    ha = HomeAssistantClient()

    try:
        items = await ha.get_todo_items()
        return items
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Failed to fetch todo items: {e}")


@router.get("/upcoming")
async def get_upcoming() -> dict[str, Any]:
    """Get combined upcoming calendar events and todos.

    Returns:
        Combined view of upcoming events and pending tasks.
    """
    ha = HomeAssistantClient()

    try:
        events = await ha.get_calendar_events(hours=48)  # Next 2 days
        todos = await ha.get_todo_items()

        # Filter incomplete todos
        pending_todos = [t for t in todos if t.get("status") != "completed"]

        return {
            "events": events,
            "todos": pending_todos,
            "event_count": len(events),
            "todo_count": len(pending_todos),
        }
    except Exception as e:
        raise HTTPException(status_code=500, detail=f"Failed to fetch upcoming data: {e}")
