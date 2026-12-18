# Iconik webhook ingestion

The Lambda reads messages from SQS and sends their original JSON bodies to MAM,
signed with HMAC. API Gateway tags each message with a `webhookType` SQS message
attribute, which the Lambda uses to pick the MAM endpoint:

| API Gateway path      | `webhookType`   | MAM endpoint                                                                            |
| --------------------- | --------------- | --------------------------------------------------------------------------------------- |
| `POST /asset/publish` | `asset/publish` | `PUT /api/iconik/assets/<asset ID>/atom`, then `PUT /api/iconik/assets/<asset ID>/file` |
| `POST /asset/update`  | `asset/update`  | `PUT /api/iconik/assets/<asset ID>/metadata`                                            |

Messages with missing or `test` attributes, unknown types, legacy create and
file events, and publish or metadata events without a valid asset ID are logged
and discarded.

It reads the hostname and
HMAC secret from Secrets Manager at
`media-service/<STAGE>/media-atom-maker/hostname` and
`media-service/<STAGE>/media-atom-maker/hmac-secret`.

The atom endpoint creates or finds an atom for the asset and writes its URL to
Iconik. If that update fails, the request fails and the webhook is retried.
The file endpoint
looks up the existing atom and starts a self-hosted upload of a closed source
file. It returns 404 if the mapping or atom is missing; if no closed file is
available, the request is retried. Metadata updates are logged and acknowledged without
syncing, and will not be replayed. Deploy the MAM handlers before routing
webhooks to them; otherwise messages will be retried and eventually move to the
dead-letter queue.

The `iconik.socials.intergration.enabled` MAM configuration defaults to `false` and is
used by the atom and file handlers; the metadata placeholder remains log-only.
While the switch is disabled, publish requests are retried and
eventually move to the dead-letter queue. Enable it only after
provisioning the stage's Iconik asset-to-atom DynamoDB table and confirming the
current functionality is suitable for the stage.

Successful requests are acknowledged. Invalid JSON is logged and discarded.
Other HTTP errors and network failures are reported as individual batch
failures, retried by SQS, and eventually sent to the dead-letter queue.
If secrets cannot be read, the whole batch is retried. SQS delivery is
at least once, so MAM must tolerate duplicate webhooks. Discarded messages
with valid JSON are logged with their payloads. Publish endpoints are called in
order: the file endpoint is called only after the atom endpoint returns a 2xx
response. If either fails, the whole message is retried and an earlier successful
endpoint may be called again.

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
