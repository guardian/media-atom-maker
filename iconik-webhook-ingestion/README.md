# Iconik webhook ingestion

The Lambda reads messages from SQS and sends their original JSON bodies to
`POST /api/iconik/webhook` in MAM, signed with HMAC. It reads the hostname and
HMAC secret from Secrets Manager at
`media-service/<STAGE>/media-atom-maker/hostname` and
`media-service/<STAGE>/media-atom-maker/hmac-secret`.

The MAM webhook endpoint currently logs the received JSON and returns 200; it
does not process the event. Deploy MAM with this endpoint before sending
webhooks, otherwise requests will be retried and eventually move to the
dead-letter queue.

Successful requests are acknowledged. Invalid JSON is logged and discarded.
Other HTTP errors and network failures are reported as individual batch
failures, retried by SQS, and eventually sent to the dead-letter queue.
If secrets cannot be read, the whole batch is retried. SQS delivery is
at least once, so MAM must tolerate duplicate webhooks. Logs include message
IDs but not webhook payloads. MAM logs the payload.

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
Iconik using the stack's `WebhookUrl` output and retrieve the API key value
using the `ApiKeyId` output. The dead-letter queue alarm's SNS topic needs a
subscription before it can notify anyone.
