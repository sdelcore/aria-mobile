"""Watch vault for file changes with debouncing."""

import asyncio
from pathlib import Path
from typing import Callable, Awaitable

from watchdog.observers import Observer
from watchdog.events import FileSystemEventHandler, FileModifiedEvent

from ..config import settings


class DebouncedHandler(FileSystemEventHandler):
    """File system event handler with debouncing.

    Syncthing and SAF may trigger multiple rapid writes for a single change.
    This handler debounces events to avoid processing the same file multiple times.
    """

    def __init__(
        self,
        callback: Callable[[str], Awaitable[None]],
        debounce_seconds: float = 2.0,
    ):
        self.callback = callback
        self.debounce_seconds = debounce_seconds
        self._pending: dict[str, asyncio.TimerHandle] = {}
        self._loop: asyncio.AbstractEventLoop | None = None

    def set_loop(self, loop: asyncio.AbstractEventLoop) -> None:
        """Set the event loop for scheduling callbacks."""
        self._loop = loop

    def on_modified(self, event: FileModifiedEvent) -> None:
        """Handle file modification events."""
        if event.is_directory:
            return

        # Only process markdown files
        if not event.src_path.endswith(".md"):
            return

        self._schedule_callback(event.src_path)

    def on_created(self, event: FileModifiedEvent) -> None:
        """Handle file creation events (new conversations)."""
        if event.is_directory:
            return

        if not event.src_path.endswith(".md"):
            return

        self._schedule_callback(event.src_path)

    def _schedule_callback(self, file_path: str) -> None:
        """Schedule a debounced callback for the file."""
        if self._loop is None:
            return

        # Cancel any existing timer for this file
        if file_path in self._pending:
            self._pending[file_path].cancel()

        # Schedule new callback
        handle = self._loop.call_later(
            self.debounce_seconds,
            lambda: asyncio.create_task(self._run_callback(file_path)),
        )
        self._pending[file_path] = handle

    async def _run_callback(self, file_path: str) -> None:
        """Run the callback and clean up."""
        self._pending.pop(file_path, None)
        try:
            await self.callback(file_path)
        except Exception as e:
            print(f"Error in vault watcher callback for {file_path}: {e}")


class VaultWatcher:
    """Watches the vault Messages folder for changes."""

    def __init__(
        self,
        vault_path: Path | None = None,
        debounce_seconds: float = 2.0,
    ):
        self.vault_path = vault_path or settings.vault_path
        self.messages_path = self.vault_path / settings.aria_folder / "Messages"
        self.debounce_seconds = debounce_seconds
        self._observer: Observer | None = None
        self._handler: DebouncedHandler | None = None

    def start(
        self,
        callback: Callable[[str], Awaitable[None]],
        loop: asyncio.AbstractEventLoop | None = None,
    ) -> None:
        """Start watching the Messages folder.

        Args:
            callback: Async function to call when a file changes.
                     Receives the file path as argument.
            loop: Event loop to use for callbacks (defaults to current loop)
        """
        if not self.messages_path.exists():
            print(f"Warning: Messages path does not exist: {self.messages_path}")
            # Create directory if it doesn't exist
            self.messages_path.mkdir(parents=True, exist_ok=True)

        loop = loop or asyncio.get_event_loop()

        self._handler = DebouncedHandler(callback, self.debounce_seconds)
        self._handler.set_loop(loop)

        self._observer = Observer()
        self._observer.schedule(self._handler, str(self.messages_path), recursive=False)
        self._observer.start()

        print(f"Vault watcher started on: {self.messages_path}")

    def stop(self) -> None:
        """Stop watching."""
        if self._observer:
            self._observer.stop()
            self._observer.join()
            self._observer = None
            print("Vault watcher stopped")

    @property
    def is_running(self) -> bool:
        """Check if the watcher is running."""
        return self._observer is not None and self._observer.is_alive()
