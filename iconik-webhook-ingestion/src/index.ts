import type { SQSBatchResponse, SQSEvent } from 'aws-lambda';

export function handler(event: SQSEvent): Promise<SQSBatchResponse> {
  for (const record of event.Records) {
    console.log(
      JSON.stringify({
        message: 'Received Iconik webhook',
        sqsMessageId: record.messageId
      })
    );
  }

  return Promise.resolve({ batchItemFailures: [] });
}
