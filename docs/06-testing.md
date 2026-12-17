# Testing

## Unit tests
To run unit tests, run:

```bash
sbt test
```

### Draft creation authentication

`PanDomainAuthActions` overrides the dependency's per-secret verification with
explicit English date parsing. Only the freshness check normalizes `Sept` to
`Sep`; signature verification uses the exact original header text. This applies
to all existing HMAC actions, while retaining key selection and browser fallback.
It does not change the JVM locale or upgrade dependencies.

## Blackbox tests
To run the blackbox tests against a deployed environment, first download the config:

```bash
./scripts/fetch-blackbox-test-config.sh
```

Then run the tests:

```bash
sbt integrationTests/test
```
