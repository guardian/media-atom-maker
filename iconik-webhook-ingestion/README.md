# Iconik webhook ingestion

The Lambda reads messages from SQS and sends their original JSON bodies to MAM,
signed with HMAC. API Gateway tags each message with a `webhookType` SQS message
attribute, which the Lambda uses to pick the MAM endpoint:

| API Gateway path      | `webhookType`   | MAM endpoint                                      |
| --------------------- | --------------- | ------------------------------------------------- |
| `POST /asset/publish` | `asset/publish` | `POST /api/iconik/assets/<asset ID>/publications` |
| `POST /asset/update`  | `asset/update`  | `POST /api/iconik/assets/<asset ID>/metadata`     |

For messages already in SQS, missing or `test` attributes still route to the
MAM test endpoint. Unknown types, legacy create and file events, and publish or
metadata events without a valid asset ID are logged and discarded.

It reads the hostname and
HMAC secret from Secrets Manager at
`media-service/<STAGE>/media-atom-maker/hostname` and
`media-service/<STAGE>/media-atom-maker/hmac-secret`.

The publish endpoint creates or finds an atom and starts an upload of a closed
source file. If no closed file is available, the request is retried. It does
not yet record publications. Metadata updates are logged and acknowledged
without syncing, and will not be replayed.

The `iconik.webhook.enabled` MAM configuration defaults to `false` and is
used by the asset-to-atom and webhook handlers. The test webhook remains
log-only. While the switch is disabled, publish and metadata requests are
retried and eventually move to the dead-letter queue. Enable it only after
provisioning the stage's Iconik asset-to-atom DynamoDB table and confirming the
current functionality is suitable for the stage.

Successful requests are acknowledged. Invalid JSON is logged and discarded.
Other HTTP errors and network failures are reported as individual batch
failures, retried by SQS, and eventually sent to the dead-letter queue.
If secrets cannot be read, the whole batch is retried. SQS delivery is
at least once, so MAM must tolerate duplicate webhooks. Discarded messages
with valid JSON are logged with their payloads.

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
CloudFormation stack, then updates the Lambda code. Remove any existing Iconik
webhooks for `/webhook`, `/asset/create` and `/file/update` before deploying,
as these paths will no longer exist. When the MAM handlers are ready, configure
Iconik using `AssetPublishWebhookUrl` and `AssetUpdateWebhookUrl` and retrieve
the API key value using `ApiKeyId`. The dead-letter queue alarm's SNS topic
needs a subscription before it can notify anyone.
