import {
  GetSecretValueCommand,
  SecretsManagerClient
} from '@aws-sdk/client-secrets-manager';
import { awsConfig } from './config';

const client = new SecretsManagerClient(awsConfig);

export async function readSecretValue(
  secretName: string
): Promise<string | undefined> {
  const secret = await client.send(
    new GetSecretValueCommand({ SecretId: secretName })
  );
  return secret.SecretString;
}
