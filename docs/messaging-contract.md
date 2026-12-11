# Workload JMS contract

Workload receives JSON messages on `workload.changes`. Each message includes:

- `operationId` is the UUID for the operation. CRM reuses it when it retries that operation.
- `sequence` is the ID that CRM's database generates for the row in `workload_outbox`, its table of outgoing changes. If the row gets ID `8`, CRM sends `"sequence": 8`.
- The message carries either `change` to add or cancel a class, or `profile` to update a trainer. A profile update includes `trainerUsername` and uses the same number for `profile.revision` and `sequence`.

The operation ID is shared across class and profile operations for every trainer. Exact retries leave the projection intact. Conflicting reuse yields `CONFLICT`. A rebuild replaces the operation history covered by its cutoff.

When CRM takes a snapshot of its trainers and schedule, it sends the highest outbox ID at that point as the `cutoff`. After Workload applies a snapshot with `cutoff: 8`, it skips late messages with sequence `8` or lower because the snapshot already includes their effects. A message with sequence `9` is newer than that snapshot.

## Valid messages

    {"operationId":"dc74db1d-5660-43c8-865f-75e3e05f9ef3","sequence":1,"change":{"trainingId":1,"trainerUsername":"ana.rojas","trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":true,"trainingDate":"2026-10-20","trainingDuration":45,"actionType":"ADD"}}

    {"operationId":"fa98430e-3ace-4295-8c39-eca9ae97568e","sequence":2,"change":{"trainingId":1,"trainerUsername":"ana.rojas","trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":true,"trainingDate":"2026-10-20","trainingDuration":45,"actionType":"DELETE"}}

    {"operationId":"ab80afde-118d-4dab-b91a-281010d40790","sequence":3,"trainerUsername":"ana.rojas","profile":{"trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":false,"revision":3}}

## Rejected messages

The examples below go to `DLQ.workload.changes` and leave the report data unchanged.

Missing duration on ADD gives INVALID_FIELDS.

    {"operationId":"dc74db1d-5660-43c8-865f-75e3e05f9ef3","sequence":1,"change":{"trainingId":1,"trainerUsername":"ana.rojas","trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":true,"trainingDate":"2026-10-20","actionType":"ADD"}}

An unrecognized action in a cancellation gives INVALID_JSON.

    {"operationId":"fa98430e-3ace-4295-8c39-eca9ae97568e","sequence":2,"change":{"trainingId":1,"trainerUsername":"ana.rojas","trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":true,"trainingDate":"2026-10-20","trainingDuration":45,"actionType":"REMOVE"}}

Missing profile revision gives INVALID_FIELDS.

    {"operationId":"ab80afde-118d-4dab-b91a-281010d40790","sequence":3,"trainerUsername":"ana.rojas","profile":{"trainerFirstName":"Ana","trainerLastName":"Rojas","isActive":false}}

## Query

When gym-crm receives a request for a trainer's workload report, it sends the trainer's username and any date filters to `workload.queries`. Workload reads the stored totals for that trainer and returns the result to gym-crm.

- A query with `month` requires `year`. Otherwise Workload returns `400`.

## Rebuild

When a rebuild is requested through gym-crm, CRM captures a snapshot of its trainer profiles and training schedule and sends it to `workload.rebuild`. Workload uses the snapshot to rebuild its report totals. The original schedule remains available in gym-crm.

- A rebuild with an empty CRM agenda can use empty `trainers` and `trainings` arrays. On a fresh start the cutoff is `0`. A snapshot with null arrays returns `400`.
- Workload returns `409` if the snapshot's cutoff is older than a change already applied. Repeating the current cutoff leaves the report data unchanged.

See `docs/messaging-contracts.md` in the sibling CRM repository for the JSON request and reply formats.
