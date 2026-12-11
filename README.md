# Gym Workload

Workload totals training minutes and hours by trainer, year, and month. In the Workload deployment, it consumes class additions, cancellations, trainer profiles, report queries, and snapshots from ActiveMQ Classic. The Workload MySQL schema is shared across replicas. See the [JMS contract](docs/messaging-contract.md).

## Run with Docker

From the sibling `gym-crm` checkout, follow its [messaging operations guide](../gym-crm/docs/messaging-operations.md#workload-with-two-consumers) to prepare the isolated Workload environment and start both Workload consumers.

    docker compose --env-file data/gym-postman-workload.env -p gym-postman-workload -f compose.yaml -f compose.workload.yaml --profile workload up --build -d --wait --scale gym-workload=2 gym-crm-workload

Use the protected CRM rebuild endpoint to initialize a new Workload database. Before the first snapshot, CRM report requests return 503. The shared projection survives consumer restarts. Query it through the authenticated CRM API. The integrated consumers use JMS and their business HTTP routes are disabled.

### Workload container only

From **gym-workload**, build and run the image with the `dev` profile to check health and OpenAPI without Eureka.

```bash
docker build -t gym-workload:1.0 .
docker run --rm --name gym-workload-local -p 127.0.0.1:8082:8082 -e SPRING_PROFILES_ACTIVE=dev -e SERVER_ADDRESS=0.0.0.0 gym-workload:1.0
```

Open the [health endpoint](http://127.0.0.1:8082/actuator/health) and [Swagger UI](http://127.0.0.1:8082/swagger-ui/index.html). If port 8082 is in use, choose another host port and update the URLs. Press Ctrl+C to stop the container.

### Without Docker

From the repository root, use JDK 21 and the Maven Wrapper. The wrapper downloads Maven if needed.

```powershell
.\mvnw.cmd spring-boot:run
```

On Linux or macOS, run `./mvnw spring-boot:run`. Workload runs at [localhost:8082](http://localhost:8082/swagger-ui/index.html) with in-memory H2 and the `dev` profile.

Run `.\mvnw.cmd clean verify` or `./mvnw clean verify` to test additions, cancellations, retries, permissions, and rebuilds. JaCoCo checks the 80% line coverage requirement and writes the report to `target/site/jacoco/index.html`.

## Test the integrated workflow

Register a trainee and a trainer, create a 45-minute training session, and query its report through CRM. Keep that PowerShell session open to reuse the credentials and report URL. [Gym CRM workflow](https://github.com/sofiamontieldev/gym-crm#test-the-main-workflow).

To test cancellation, delete the test trainee and query the report again with the trainer's token.

```powershell
Invoke-RestMethod "$crm/api/v1/trainees/$($trainee.username)" -Method Delete -Headers $auth

$trainerLogin = Invoke-RestMethod "$crm/api/v1/auth/login" -Method Post -ContentType 'application/json' `
    -Body (@{ username = $trainer.username; password = $trainer.password } | ConvertTo-Json)

Invoke-RestMethod $reportUrl -Headers @{ Authorization = "Bearer $($trainerLogin.accessToken)" } |
    ConvertTo-Json -Depth 5
```

The first report shows 45 minutes and 0.75 hours. Once Workload applies the cancellation, the total drops to 0 minutes because the test session was the only one that month.

## Standalone development API

These routes require `Authorization: Bearer <service JWT>`. Supply an RS256 token from a development issuer. The issuer and subject are `gym-crm`, the audience is `gym-workload`, and the scope grants permission for the operation. Use the user token from CRM login when calling CRM. To call Workload directly outside Compose, set `WORKLOAD_JWT_PUBLIC_KEY_FILE` to the PEM file for the key that verifies the service token.

| Method and path | Scope | Success |
| --- | --- | --- |
| `POST /api/v1/trainer-workload-changes` | `workload.write` | `200` with the result of the addition or cancellation. |
| `GET /api/v1/reports/trainers/{trainerUsername}/workload` | `workload.read` | `200` with the trainer's report. |
| `PUT /api/v1/trainers/{trainerUsername}/workload-profile` | `workload.write` | `201` when creating a profile or `200` when the profile already exists. Empty response body. |
| `POST /api/v1/trainer-workload-snapshots` | `workload.rebuild` | `200` with an empty body. Replaces the workload projection with the supplied schedule. |

### Generate a service JWT for local tests

From `gym-workload` in PowerShell with JDK 21, issue a 30-minute `workload.read` token and copy it to the clipboard. The first run creates a local RSA key pair under your Windows profile.

```powershell
java .\tools\IssueDevServiceJwt.java | Set-Clipboard
```

Configure the standalone container once using the image built above. If `gym-workload-local` is already running, stop it first with `docker stop gym-workload-local`. This resets its in-memory test data.

```powershell
$publicKey = Join-Path $env:LOCALAPPDATA 'GymWorkload\dev-jwt\public.pem'
docker run --rm -d --name gym-workload-local -p 127.0.0.1:8082:8082 -e SPRING_PROFILES_ACTIVE=dev -e SERVER_ADDRESS=0.0.0.0 -e WORKLOAD_JWT_PUBLIC_KEY_FILE=/run/workload-public.pem --mount "type=bind,source=$publicKey,target=/run/workload-public.pem,readonly" gym-workload:1.0
```

Send the token in `Authorization: Bearer <token>`. When it expires, run the `java` command again. It reuses the same key while Workload keeps running. Keep the signing key private and use it only for local tests. A report for a trainer absent from this instance returns `404`.

### Add or cancel a session

Send `Content-Type: application/json` and supply a UUID in `Idempotency-Key` for each operation. Reuse that UUID when retrying the same request. Send `trainingDuration` as a positive integer in minutes. To cancel a session, send `actionType` as `DELETE` with a new UUID and keep the original session ID, trainer, date, and duration.

```json
{
  "trainingId": 42,
  "trainerUsername": "Ana.Lopez",
  "trainerFirstName": "Ana",
  "trainerLastName": "Lopez",
  "isActive": true,
  "trainingDate": "2026-12-03",
  "trainingDuration": 45,
  "actionType": "ADD"
}
```

```json
{
  "trainingId": 42,
  "actionType": "ADD",
  "result": "APPLIED",
  "changeInMinutes": 45,
  "message": "The trainer's workload changed by +45 min."
}
```

A cancellation that removes minutes returns `APPLIED` with a negative `changeInMinutes`. An identical retry returns `ALREADY_APPLIED` with `0` and `This request was already processed.` A valid request that leaves the total unchanged returns `NO_CHANGE` with `0` and `The request was recorded with a 0-minute change.`

### Monthly report

The `year` (1–9999) and `month` (1–12) filters are optional. The endpoint returns all recorded periods without filters, the full year with `year`, or a single month with both. A known trainer with no records for the selected period gets an empty `periods` array.

```json
{
  "trainerUsername": "Ana.Lopez",
  "firstName": "Ana",
  "lastName": "Lopez",
  "status": "ACTIVE",
  "unit": "MINUTES",
  "periods": [{"year": 2026, "month": 12, "trainingDuration": 45, "trainingHours": 0.75}]
}
```

### Update a profile or rebuild from the schedule

The `PUT` endpoint updates the trainer's name and status without changing their minutes. The `revision` field is a nonnegative integer. Workload ignores older revisions and returns `409` if a request reuses a revision with different values.

```json
{"trainerFirstName": "Ana", "trainerLastName": "Lopez", "isActive": true, "revision": 1}
```

A snapshot contains all trainers and their current training sessions. Each session must reference a trainer included in the same payload. CRM builds this payload when its rebuild endpoint is called.

```json
{
  "trainers": [
    {
      "trainerUsername": "Ana.Lopez",
      "profile": {"trainerFirstName": "Ana", "trainerLastName": "Lopez", "isActive": true, "revision": 1}
    }
  ],
  "trainings": [
    {"trainingId": 42, "trainerUsername": "Ana.Lopez", "trainingDate": "2026-12-03", "trainingDuration": 45}
  ]
}
```

### Errors and diagnostics

| Code | Meaning |
| --- | --- |
| `400` | Invalid data, `month` without `year`, or a missing or invalid `Idempotency-Key` on a change request. |
| `401` | Missing, invalid, or expired service token. Problem type `/problems/service-authentication-required`. |
| `403` | A valid token lacks the required scope. Problem type `/problems/access-denied`. |
| `404` | Workload has no record for the requested trainer. |
| `409` | The idempotency key, session ID, or profile revision conflicts with stored data. |
| `503` | Workload is waiting for the schedule or H2 is unavailable. |

Errors use `application/problem+json` with English messages. A `401` response includes `WWW-Authenticate: Bearer`. Use `X-Transaction-Id` to trace a request in CRM and Workload logs.

```json
{
  "type": "about:blank",
  "title": "Service Unavailable",
  "status": 503,
  "detail": "Workload is waiting for the training schedule from CRM.",
  "instance": "/api/v1/reports/trainers/Ana.Lopez/workload",
  "transactionId": "bd82a925-fbd3-4f16-80b7-522e0bc323ec"
}
```
