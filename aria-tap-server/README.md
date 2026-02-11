# Aria.tap Server

ARIA CRM/LLM server that manages message suggestions and insights.

## Features

- **Vault Watcher**: Monitors Obsidian vault for new messages (via Syncthing)
- **LLM Suggestions**: Generates reply suggestions using Anthropic Claude
- **Home Assistant Integration**: Pushes actionable notifications, retrieves calendar/todos
- **SMS Gateway**: Triggers SMS sends via Home Assistant -> ARIA app

## Architecture

```
┌─────────────────┐      ┌─────────────────┐      ┌─────────────────┐
│   ARIA App      │      │  Obsidian Vault │      │  Aria.tap       │
│   (Android)     │──────│  (Syncthing)    │──────│  Server         │
│                 │ SAF  │                 │  FS  │  (FastAPI)      │
│ • SMS/MMS sync  │      └────────┬────────┘      │                 │
│ • Contacts sync │               │               │ • LLM engine    │
│ • SMS gateway   │               ▼               │ • Vault watcher │
│                 │      ┌─────────────────┐      │ • CRM insights  │
│                 │◀─────│ Home Assistant  │◀─────│                 │
│                 │Intent│                 │ API  │                 │
└─────────────────┘      │ • Notifications │      └─────────────────┘
                         │ • Calendar/Todos│
                         └─────────────────┘
```

## Quick Start

### 1. Configuration

Copy the example environment file:

```bash
cp .env.example .env
```

Edit `.env` with your settings:

```env
ARIATAP_VAULT_PATH=/path/to/obsidian-vault
ARIATAP_HA_URL=http://homeassistant.local:8123
ARIATAP_HA_TOKEN=your_long_lived_access_token
ARIATAP_ANTHROPIC_API_KEY=sk-ant-your-api-key
ARIATAP_MOBILE_DEVICE_ID=mobile_app_your_phone
```

### 2. Run with Docker

```bash
cd docker
docker-compose up -d
```

### 3. Run locally (development)

```bash
# Install dependencies
pip install -e ".[dev]"

# Run server
python -m ariatap.main
```

## API Endpoints

### Health
- `GET /api/health` - Basic health check
- `GET /api/health/detailed` - Detailed status of all services

### Messages
- `GET /api/messages/conversations` - List all conversations
- `GET /api/messages/conversations/pending` - List conversations needing response
- `GET /api/messages/conversations/{contact_name}` - Get specific conversation

### Suggestions
- `GET /api/suggestions/pending` - Generate suggestions for all pending conversations
- `POST /api/suggestions/generate/{contact_name}` - Generate suggestions for a contact
- `POST /api/suggestions/push/{contact_name}` - Generate and push notification

### Actions
- `POST /api/actions/send-sms` - Trigger SMS send via HA -> ARIA
- `POST /api/actions/handle-notification` - Handle notification action button tap

### Calendar
- `GET /api/calendar/events` - Get calendar events from Home Assistant
- `GET /api/calendar/todos` - Get to-do items from Home Assistant
- `GET /api/calendar/upcoming` - Combined upcoming events and todos

## Home Assistant Setup

### Automation for handling notification actions

```yaml
automation:
  - alias: "ARIA Reply Handler"
    trigger:
      platform: event
      event_type: mobile_app_notification_action
    condition:
      condition: template
      value_template: "{{ trigger.event.data.action.startswith('REPLY_') }}"
    action:
      - service: rest_command.aria_handle_reply
        data:
          action: "{{ trigger.event.data.action }}"
          phone: "{{ trigger.event.data.phone_number }}"
          suggestions: "{{ trigger.event.data.suggestions | to_json }}"

rest_command:
  aria_handle_reply:
    url: "http://aria.tap:8000/api/actions/handle-notification"
    method: POST
    content_type: "application/json"
    payload: '{"action":"{{ action }}","phone_number":"{{ phone }}","suggestions":{{ suggestions }}}'
```

## Vault Structure

The server expects the ARIA vault structure:

```
Obsidian Vault/
├── ARIA/
│   ├── Messages/
│   │   ├── Contact_Name.md
│   │   └── ...
│   ├── Contacts/
│   │   ├── Contact_Name.md
│   │   └── ...
│   ├── AI-Logs/           (server writes)
│   │   └── Contact_Name_2024-12-30_10-30-00.md
│   ├── CRM/               (server writes)
│   │   └── Contact_Name.md
│   └── Config.md          (optional user context)
```

### User Context (ARIA/Config.md)

```markdown
# ARIA Configuration

## User Context

I work as a software engineer. I prefer casual texting style
with friends but more formal with family and colleagues.
```

## Development

```bash
# Install dev dependencies
pip install -e ".[dev]"

# Run tests
pytest

# Format code
ruff format src/

# Lint
ruff check src/
```

## License

Part of the ARIA project.
