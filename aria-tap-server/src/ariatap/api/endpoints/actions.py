"""Action handling endpoints (notification responses, SMS sending)."""

from fastapi import APIRouter, HTTPException
from pydantic import BaseModel

from ...services.homeassistant import HomeAssistantClient
from ...models.suggestion import NotificationActionPayload, SendSmsRequest

router = APIRouter(prefix="/actions", tags=["actions"])


class ActionResponse(BaseModel):
    """Response from an action."""

    status: str
    message: str | None = None
    phone_number: str | None = None


@router.post("/send-sms", response_model=ActionResponse)
async def send_sms(request: SendSmsRequest):
    """Trigger SMS send via Home Assistant -> ARIA app.

    This endpoint sends a command to Home Assistant which broadcasts
    an intent to the ARIA app's ExternalSmsSendReceiver.
    """
    ha = HomeAssistantClient()

    success = await ha.trigger_sms_send(request.phone_number, request.message)

    if success:
        return ActionResponse(
            status="triggered",
            message=request.message,
            phone_number=request.phone_number,
        )
    else:
        raise HTTPException(
            status_code=500,
            detail="Failed to trigger SMS send via Home Assistant",
        )


@router.post("/handle-notification", response_model=ActionResponse)
async def handle_notification_action(payload: NotificationActionPayload):
    """Handle user tapping a notification action button.

    This endpoint is called by Home Assistant automation when the user
    taps one of the suggestion buttons on a notification.

    Expected payload:
    {
        "action": "REPLY_0" | "REPLY_1" | "REPLY_2",
        "phone_number": "+1234567890",
        "suggestions": ["suggestion 1", "suggestion 2", "suggestion 3"]
    }
    """
    if not payload.action.startswith("REPLY_"):
        raise HTTPException(status_code=400, detail=f"Invalid action: {payload.action}")

    try:
        # Extract suggestion index from action (REPLY_0, REPLY_1, REPLY_2)
        idx = int(payload.action.split("_")[1])
    except (IndexError, ValueError):
        raise HTTPException(status_code=400, detail=f"Invalid action format: {payload.action}")

    if idx < 0 or idx >= len(payload.suggestions):
        raise HTTPException(
            status_code=400,
            detail=f"Suggestion index {idx} out of range (have {len(payload.suggestions)})",
        )

    message = payload.suggestions[idx]

    # Trigger SMS send
    ha = HomeAssistantClient()
    success = await ha.trigger_sms_send(payload.phone_number, message)

    if success:
        return ActionResponse(
            status="sent",
            message=message,
            phone_number=payload.phone_number,
        )
    else:
        raise HTTPException(
            status_code=500,
            detail="Failed to trigger SMS send",
        )


@router.post("/dismiss/{contact_name}")
async def dismiss_conversation(contact_name: str, hours: int = 8):
    """Dismiss a conversation temporarily.

    Note: This would need to be implemented with persistent storage
    on the server side, or synced back to the ARIA app.
    """
    # TODO: Implement dismissal storage
    return ActionResponse(
        status="dismissed",
        message=f"Dismissed {contact_name} for {hours} hours",
    )
