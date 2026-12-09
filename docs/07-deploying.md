# Deploying

## Infrastructure
The infrastructure is managed in a Cloud Formation template stored in the Editorial tools platform repository. This is deployed using the riff-raff project `media-service:media-atom-maker::cloudformation`.

## App
The app is deployed with RiffRaff under `media-service:media-atom-maker`.

## Iconik webhook infrastructure

The Iconik API Gateway, queues and Lambda are defined in [cdk](../cdk/).
The app's Riff-Raff configuration deploys them to CODE or PROD after uploading
the Lambda artifact. See the [Lambda README](../iconik-webhook-ingestion/README.md)
for its current scaffold behavior and deployment warning.

## Prout
We use [Prout](https://github.com/guardian/prout) to check if a PR has been deployed.
