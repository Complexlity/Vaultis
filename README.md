# Vaultis Payment Gateway

## Overview
A fault-tolerant, idempotent payment gateway engineered for zero-loss fund management across the full transaction lifecycle (Authorize, Capture, Void, Refund).

## Key Features
- Idempotency - Request to the app and integration bank are all unique and can be replayed in app or network failures
- Fault Tolerance - Different parts of the app might fail but states and funds are not lost
- Crash Recovery - Network failure are retried using exponential backoff and jitter and on startup or crash, pending payments are replayed with combination of idempotency key and last payment state. 
- State Machine - Ensure all states follow the right path e.g a captured  
```text
PENDING → AUTHORIZED → CAPTURED → REFUNDED
   ↓          ↓           ↓
DECLINED    VOIDED      REFUNDED
```

## Architecture
```mermaid
flowchart TB
    OS((Walmart))

    subgraph gateway["Vaultis Payment Gateway"]
        API[Gateway API]
        SM[State Machine]
        IK[Idempotency Layer]
        BC[Bank Client]
        GD[(Receipts DB)]
        API --> SM
        SM --> IK
        IK --> BC
        SM --> GD
    end

    subgraph bank["Mock Bank API"]
        BA[Bank API]
        BD[(Bank DB)]
        BA --> BD
    end

    OS -.->|"order_id, customer_id, card, amount"| API
    BC -->|HTTP + Idempotency-Key| BA
```

## Core Concepts
- Every post request to the gateway comes with an idempotency key which lasts for 24 hours
- Every post request to the bank api, uses the payment id to generate a replayable idempotency key to authorize, capture and void requests
- Before sending a request to the bank client, it is marked `bankPending` (different for the gateway pending state). This ensures that if the gateway fails before the bank responds, it's used for crash recovery by querying the bank api again


## API Design
GET /api/payments - List all payments
GET /api/payments/{orderId} - Get payment by order_id, order_id is unique
GET /api/payments/customer/{customerId} - Get payments by customer
POST /api/payments - Creates payment and calls bank to authorize. Returns declined (insufficient funds) or authorized
POST /api/payments/{paymentReference}/void - Void an authorized payment by reference
POST /api/payments/{paymentReference}/refund - Refund a previously captured payment
POST /api/payments/{paymentReference}/capture - Capture and authorized payment

## Bank Integration
Mock bank is a simple generic banking API that processes card transactions using a double-entry accounting model with accounts and transaction ledger. It supports authorization holds, captures, voids, and refunds with idempotency keys.
It is found in `/bank`

## Database Schema
- **Gateway (SQLite):** `payments`, `idempotency_keys`
- **Mock bank (PostgreSQL):** `accounts`, `transactions`, `idempotency_keys`

## Configuration Options
Configured in `src/main/resources/application.properties`:
- `spring.datasource.url` - Gateway SQLite database location.
- `bank.url` - Mock bank API base URL; Docker Compose overrides this for the container network.
- `recovery.enabled` - Enable startup recovery of pending bank calls (`false` by default).
- `server.error.include-stacktrace` / `server.error.include-message` - Control error details in responses.
- `spring.devtools.*` - Development restart and LiveReload settings.

## Failure Handling
- Gateway Failure: On restart, all `bankPending` (i.e gateway failed when expecting reply from the bank) payments are retried and their final state updated. 
- All `pending` (i.e gateway failed before sending request to bank) are also retried
- Bank Failure: Payments stay in the same state but idempotency record is updated so the user can retry. Payment should not be changed in theory to voided because the bank is the source of truth and if the bank has not confirmed the void then the gateway is inaccurate


## Local Development

**Prerequisites**
- Docker Desktop (includes Docker Compose), or Docker Engine with the Compose plugin.
- Ports `8080`, `8787`, and `5432` available.
- Java, Go, Maven, and Make are not required; Docker builds and runs the services.

**Start the app**
```bash
docker compose up --build
```

- Gateway: <http://localhost:8080>
- Gateway API docs: <http://localhost:8080/swagger-ui/index.html>
- Mock bank docs: <http://localhost:8787/docs>

Stop with `Ctrl+C`, or run `docker compose down`.
