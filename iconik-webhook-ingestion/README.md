# Iconik webhook ingestion

This scaffold logs the SQS message ID for each received webhook. It does not
log the payload or send it to MAM.

**Successful invocations acknowledge the messages**, so SQS deletes them.
Do not deploy this scaffold if webhook events need to be retained or processed.

To check and build it:

```sh
yarn install --frozen-lockfile
yarn test:ci
yarn lint:ci
yarn typecheck
yarn build
```

The bundle is written to `target/index.js` and exports `handler` for the
Lambda runtime. CI packages it as `target/iconik-webhook-ingestion.zip` and
publishes it to Riff-Raff with the CDK templates.

The Riff-Raff deployment uploads the zip, deploys the CODE or PROD
CloudFormation stack, then updates the Lambda code. After deployment, configure
Iconik using the stack's `WebhookUrl` output and retrieve the API key value
using the `ApiKeyId` output. The dead-letter queue alarm's SNS topic needs a
subscription before it can notify anyone.
