"""Configuration settings for Aria.tap server."""

from pathlib import Path
from pydantic_settings import BaseSettings


class Settings(BaseSettings):
    """Application settings loaded from environment variables."""

    # Vault configuration (local Syncthing-synced directory)
    vault_path: Path = Path("/data/obsidian-vault")
    aria_folder: str = "ARIA"

    # Home Assistant configuration
    ha_url: str = "http://homeassistant.local:8123"
    ha_token: str = ""

    # LLM configuration (Anthropic)
    anthropic_api_key: str = ""
    anthropic_model: str = "claude-haiku-4-5-20251001"

    # Notification settings
    mobile_device_id: str = "mobile_app_pixel_8"

    # Server settings
    debug: bool = False

    class Config:
        env_file = ".env"
        env_prefix = "ARIATAP_"

    @property
    def aria_path(self) -> Path:
        """Path to ARIA folder in vault."""
        return self.vault_path / self.aria_folder

    @property
    def messages_path(self) -> Path:
        """Path to Messages folder."""
        return self.aria_path / "Messages"

    @property
    def contacts_path(self) -> Path:
        """Path to Contacts folder."""
        return self.aria_path / "Contacts"

    @property
    def ai_logs_path(self) -> Path:
        """Path to AI-Logs folder."""
        return self.aria_path / "AI-Logs"


settings = Settings()
