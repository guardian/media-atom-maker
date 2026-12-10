# Iconik webhook ingestion

The Lambda reads messages from SQS and sends their original JSON bodies to MAM,
signed with HMAC. API Gateway tags each message with a `webhookType` SQS message
attribute, which the Lambda uses to pick the MAM endpoint:

| API Gateway path      | `webhookType`   | MAM endpoint                                      |
| --------------------- | --------------- | ------------------------------------------------- |
| `POST /webhook`       | `test`          | `POST /api/iconik/webhook`                        |
| `POST /asset/create`  | `asset/create`  | `POST /api/iconik/assets/<data.asset_id>/atom`    |
| `POST /asset/publish` | `asset/publish` | `POST /api/iconik/assets/<asset ID>/publications` |
| `POST /file/update`   | `file/update`   | `POST /api/iconik/assets/<data.asset_id>/upload`  |
| `POST /asset/update`  | `asset/update`  | `POST /api/iconik/assets/<asset ID>/metadata`     |

Messages without the attribute are treated as `test`. Messages with an unknown
`webhookType`, payloads without a valid `data.asset_id`, and `file/update`
payloads whose `data.status` is not `CLOSED` (the file is still uploading to
Iconik) are logged with their payload and discarded.

`file/update` is for an Iconik webhook on the `files` realm (create and update
operations). MAM copies the asset's original file into a new self-hosted
upload on the asset's atom, and ignores files it has already uploaded. MAM
looks up the webhook's file (`data.id`) in the Iconik Files API, because the
asset's file list can lag behind. If the file isn't `CLOSED` yet, MAM returns
503 so the message is retried.

Whenever MAM creates or finds the atom for an asset (`asset/create` and
`file/update`), it sets the asset's `external_id` to the atom ID and its
`external_link` to the atom's MAM URL, unless `external_id` already matches. If
this fails, `asset/create` returns 502 so the message is retried, while
`file/update` carries on with the upload.

`asset/update` is for an Iconik webhook on assets with the `entity` and
`metadata` realms (update operation). Renaming an asset is an `entity` update,
so without that realm title changes never reach MAM. For `asset/update` and `asset/publish`, the asset ID is
taken from `data.asset_id`, falling back to the top-level `object_id`. MAM fetches the asset and fills in the atom's title
(from the asset title) and duration. It only
replaces the title if it hasn't been edited in MAM since it was last set from
Iconik, and only sets the duration if the atom has none. If nothing changes,
MAM does not write to the atom.

`asset/publish` fires when an asset is published to a social platform from
Iconik. MAM fetches the asset's publications from Iconik and stores them
against the asset.

It reads the hostname and
HMAC secret from Secrets Manager at
`media-service/<STAGE>/media-atom-maker/hostname` and
`media-service/<STAGE>/media-atom-maker/hmac-secret`.

The MAM endpoints currently log the received JSON and return 200; they
do not process the event. Deploy MAM with these endpoints before sending
webhooks, otherwise requests will be retried and eventually move to the
dead-letter queue.

Successful requests are acknowledged. Invalid JSON is logged and discarded.
Other HTTP errors and network failures are reported as individual batch
failures, retried by SQS, and eventually sent to the dead-letter queue.
If secrets cannot be read, the whole batch is retried. SQS delivery is
at least once, so MAM must tolerate duplicate webhooks. Logs include message
IDs but not webhook payloads. MAM logs the payloads it receives.

To check and build it:

```sh
yarn install --frozen-lockfile
yarn test:ci
yarn lint:ci
yarn typecheck
yarn build
```

For local AWS access, use the `media-service` profile. `STAGE` defaults to
`DEV` locally and must be set in Lambda.

The bundle is written to `target/index.js` and exports `handler` for the
Lambda runtime. CI packages it as `target/iconik-webhook-ingestion.zip` and
publishes it to Riff-Raff with the CDK templates.

The Riff-Raff deployment uploads the zip, deploys the CODE or PROD
CloudFormation stack, then updates the Lambda code. After deployment, configure
Iconik using the stack's `WebhookUrl`, `AssetCreateWebhookUrl` and `AssetPublishWebhookUrl` outputs and retrieve the API key value
using the `ApiKeyId` output. The dead-letter queue alarm's SNS topic needs a
subscription before it can notify anyone.
