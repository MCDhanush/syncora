# Frame — watch together

A responsive black-and-white watch room for private screen sharing, voice, and MQTT chat.

## Stack

- Vite, React, TypeScript, and LiveKit React components
- Go and Gin API
- MongoDB Atlas for room data
- Upstash Redis for rate limits and temporary presence
- HiveMQ Cloud over MQTT/WSS for chat and room events
- LiveKit/WebRTC for screen sharing and voice

Docker is not used by this project.

## Requirements

- Node.js 22+
- Go 1.23+
- MongoDB Atlas connection string
- Upstash Redis TCP/TLS connection string
- HiveMQ Cloud cluster and restricted client credentials
- A reachable LiveKit server and API credentials

These services can use their free plans where available. LiveKit Community Edition must still run on a machine or server you control unless you use a managed allowance.

## Configuration

1. Replace every placeholder in the root `.env` file.
2. Keep `apps/web/.env` pointed at the API:

```env
VITE_API_URL=http://localhost:8080/v1
```

The Go API automatically reads the root `.env` during local development. Existing operating-system environment variables take precedence.

Generate application secrets rather than reusing service passwords. Both values should be long random strings:

```env
JWT_SECRET=at-least-32-random-characters
INVITE_PEPPER=at-least-16-random-characters
```

Upstash must provide a Redis TCP endpoint compatible with `go-redis`, normally beginning with `rediss://`. A REST-only URL will not work.

The HiveMQ credential returned to browsers must be a restricted MQTT client credential, never an administrator credential. Configure broker permissions before public deployment. Strict dynamic per-room isolation requires HiveMQ authorization rules or an authenticated MQTT gateway.

## Run locally

Terminal 1 — API:

```bash
go mod tidy
go run ./apps/api/cmd/server
```

Terminal 2 — frontend:

```bash
cd apps/web
npm install
npm run dev
```

Open `http://localhost:5173`.

## Validation

```bash
go test ./...

cd apps/web
npm run lint
npm run build
```

## Production requirements

- Serve the frontend and API over HTTPS.
- Use `wss://` endpoints for LiveKit and HiveMQ.
- Allow the production frontend origin through `WEB_URL`.
- Configure LiveKit WebRTC ports, public IP discovery, and TURN support on its host.
- Restrict MongoDB Atlas and service credentials appropriately.
- Never commit `.env`; it is ignored by Git.

## Browser limitation

Desktop Chrome, Edge, and Firefox can initiate screen sharing. Mobile browsers can join, watch, talk, and chat, but generally cannot initiate reliable screen broadcasting. Browser-tab audio depends on the browser and selected capture source.
