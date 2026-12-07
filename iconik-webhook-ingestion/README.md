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
Lambda runtime. Deployment wiring is not yet configured.
