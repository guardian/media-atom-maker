import type { SQSRecord } from 'aws-lambda';
import { postWebhook } from './hmac-request';

export async function processRecord(
  record: SQSRecord,
  url: string,
  secret: string
): Promise<void> {
  try {
    JSON.parse(record.body);
  } catch (error) {
    if (!(error instanceof SyntaxError)) {
      throw error;
    }
    console.error(
      JSON.stringify({
        message: 'Discarding webhook with invalid JSON',
        sqsMessageId: record.messageId
      })
    );
    return;
  }

  const response = await postWebhook(url, record.body, secret);
  if (!response.ok) {
    throw new Error(`MAM returned HTTP ${response.status}`);
  }
  console.log(
    JSON.stringify({
      message: 'Forwarded Iconik webhook',
      sqsMessageId: record.messageId
    })
  );
}
