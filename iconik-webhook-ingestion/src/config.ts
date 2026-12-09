import { fromNodeProviderChain } from '@aws-sdk/credential-providers';

const isRunningLocally =
  !process.env.LAMBDA_TASK_ROOT && !process.env.AWS_EXECUTION_ENV;

export const awsConfig = isRunningLocally
  ? {
      region: 'eu-west-1',
      credentials: fromNodeProviderChain({ profile: 'media-service' })
    }
  : {};

export function getSecretNames(): { hostname: string; hmac: string } {
  const stage = process.env.STAGE ?? (isRunningLocally ? 'DEV' : undefined);
  if (!stage) {
    throw new Error('STAGE must be set in Lambda');
  }

  const prefix = `media-service/${stage}/media-atom-maker`;
  return { hostname: `${prefix}/hostname`, hmac: `${prefix}/hmac-secret` };
}
