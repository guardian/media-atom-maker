# Iconik webhook ingestion

The Lambda reads messages from SQS and sends their original JSON bodies to MAM,
signed with HMAC. API Gateway tags each message with a `webhookType` SQS message
attribute, which the Lambda uses to pick the MAM endpoint:

| API Gateway path      | `webhookType`   | MAM endpoint                                      |
| --------------------- | --------------- | ------------------------------------------------- |
| `POST /webhook`       | `test`          | `POST /api/iconik/webhook`                        |
| `POST /asset/create`  | `asset/create`  | Discarded                                         |
| `POST /file/update`   | `file/update`   | Discarded                                         |
| `POST /asset/publish` | `asset/publish` | `POST /api/iconik/assets/<asset ID>/publications` |
| `POST /asset/update`  | `asset/update`  | `POST /api/iconik/assets/<asset ID>/metadata`     |

Messages without the attribute are treated as `test`. Unknown types, create
and file events, and publish or metadata events without a valid asset ID are
logged and discarded. Create and file events already in SQS are also discarded.

It reads the hostname and
HMAC secret from Secrets Manager at
`media-service/<STAGE>/media-atom-maker/hostname` and
`media-service/<STAGE>/media-atom-maker/hmac-secret`.

The publish and metadata endpoints are not implemented yet. Do not configure
Iconik to send these webhooks until their MAM handlers are deployed and enabled;
otherwise messages will be retried and eventually move to the dead-letter queue.

The `iconik.webhook.enabled` MAM configuration defaults to `false` and is
reserved for the new mutating webhook handlers. It does not change the
existing log-only endpoints. Enable it in the stage's configuration only
after deploying the complete integration.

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
CloudFormation stack, then updates the Lambda code. After deployment, configure
Iconik using the stack's `WebhookUrl`, `AssetCreateWebhookUrl` and `AssetPublishWebhookUrl` outputs and retrieve the API key value
using the `ApiKeyId` output. The dead-letter queue alarm's SNS topic needs a
subscription before it can notify anyone.
