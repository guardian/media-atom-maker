#!/usr/bin/env bash

set -e

cd pluto-message-ingestion

# The pluto lambda has its own dependencies and build,
# so we run it separately from the main app

yarn install --frozen-lockfile

pushd scripts
    yarn install --frozen-lockfile
popd

yarn test:ci
yarn lint:ci
yarn typecheck

yarn build

zip -FSjr "target/pluto-message-ingestion.zip" "target/index.js"