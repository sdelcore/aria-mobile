"""Main API router combining all endpoint modules."""

from fastapi import APIRouter

from .endpoints import health, messages, suggestions, actions, calendar

router = APIRouter(prefix="/api")

router.include_router(health.router)
router.include_router(messages.router)
router.include_router(suggestions.router)
router.include_router(actions.router)
router.include_router(calendar.router)
