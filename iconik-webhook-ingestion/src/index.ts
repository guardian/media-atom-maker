import type {
  SQSBatchItemFailure,
  SQSBatchResponse,
  SQSEvent
} from 'aws-lambda';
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
  const results = await Promise.all(
    event.Records.map(async record => {
      try {
        await processRecord(record, url, secret);
        return undefined;
      } catch (error) {
        console.error(
          JSON.stringify({
            message: 'Failed to forward Iconik webhook',
            sqsMessageId: record.messageId,
            error: error instanceof Error ? error.message : String(error)
          })
        );
        return { itemIdentifier: record.messageId };
      }
    })
  );

  return {
    batchItemFailures: results.filter(
      (failure): failure is SQSBatchItemFailure => failure !== undefined
    )
  };
}
