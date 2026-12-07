import type { SQSBatchResponse, SQSEvent } from 'aws-lambda';
import { getSecretNames } from './config';
import { processRecord } from './process-record';
import { readSecretValue } from './secrets-manager';

export async function handler(event: SQSEvent): Promise<SQSBatchResponse> {
  const names = getSecretNames();
  const [hostname, secret] = await Promise.all([
    readSecretValue(names.hostname),
    readSecretValue(names.hmac)
  ]);
  if (!hostname) {
    throw new Error('MAM hostname secret is empty');
  }
  if (!secret) {
    throw new Error('MAM HMAC secret is empty');
  }

  const url = `https://${hostname}/api/iconik/webhook`;
  const results = await Promise.allSettled(
    event.Records.map(record => processRecord(record, url, secret))
  );

  return {
    batchItemFailures: results.flatMap((result, index) => {
      if (result.status === 'fulfilled') {
        return [];
      }

      const record = event.Records[index];
      console.error(
        JSON.stringify({
          message: 'Failed to forward Iconik webhook',
          sqsMessageId: record.messageId,
          error:
            result.reason instanceof Error
              ? result.reason.message
              : String(result.reason)
        })
      );
      return [{ itemIdentifier: record.messageId }];
    })
  };
}
