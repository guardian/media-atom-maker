# Infrastructure

This directory defines the components to be deployed to AWS.

See [`package.json`](./package.json) for a list of available scripts.

CI installs dependencies with `yarn install --frozen-lockfile` and runs
`yarn typecheck`, `yarn lint`, `yarn test` and `yarn synth`. Synthesis writes
the CODE and PROD templates to `cdk.out/`.

The templates are not yet published or deployed by CI. Deployment wiring
depends on the Iconik ingestion Lambda and its build artifact being available.
