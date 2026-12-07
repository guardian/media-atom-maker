#!/usr/bin/env bash

set -e

cd iconik-webhook-ingestion

yarn install --frozen-lockfile
yarn test:ci
yarn lint:ci
yarn typecheck
yarn build

zip -FSj target/iconik-webhook-ingestion.zip target/index.js
